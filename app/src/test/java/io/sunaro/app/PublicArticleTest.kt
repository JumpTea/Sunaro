// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.letters.*
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Timeout
import org.junit.Assert.*
import org.junit.Test
import java.net.InetAddress

/** Synthetic pages and a fake HTTP call. These tests never open a socket. */
class PublicArticleTest {
    private val address = requireNotNull(ArticleAddress.parse("https://sample.example.org/notes"))

    @Test fun addressIsPublicHttpsAndNoAccountOrQueryIsAccepted() {
        for (url in listOf("http://example.org", "https://localhost", "https://docs.home",
            "https://127.0.0.1/", "https://[::1]/", "https://a.example.org:9999/",
            "https://user@example.org", "https://example.org/?request=1", "https://example.org/#section",
            "https://example.org/login", "https://login.example.org/start", "https://example.org/OAUTH/consent",
            "https://example.org/%73ign-in", "https://example.org/a%40b", "https://example.org/%2e%2e/test",
            "https://example.org/%0a", "https://example.org/%3f", "https://example.org/a%2fb",
            "https://example.org/" + "a".repeat(33), "https://example.org/" + "正".repeat(90))) {
            assertNull(url, ArticleAddress.parse(url))
        }
    }

    @Test fun retainedAddressIsExactlyTheOneRequestedAndNoCredentialsAreAdded() {
        val url = requireNotNull(ArticleAddress.parse("https://EXAMPLE.org/摘录/笔记"))
        val request = PublicArticle.request(url)
        assertEquals("GET", request.method)
        assertNull(request.body)
        assertEquals(setOf("User-Agent", "Accept", "Cache-Control"), request.headers.names())
        assertEquals("no-store", request.header("Cache-Control"))
        val item = requireNotNull(ArticlePreview(url, "选取这段", false).select(0, 2, "资料名"))
        assertEquals(request.url.toString(), item.url)
        assertEquals("选取", item.excerpt)
        assertTrue(item.article && item.valid)
        assertNull(RevisionSource.from(item))
        assertFalse(item.copy(url = "https://example.org/?private").valid)
        assertFalse(item.copy(revision = 1).valid)
    }

    @Test fun localSharedAndDocumentationAddressesAreNotPublic() {
        fun address(vararg bytes: Int) = InetAddress.getByAddress(bytes.map(Int::toByte).toByteArray())
        for (value in listOf(address(0, 1, 2, 3), address(127, 0, 0, 1), address(10, 0, 0, 1),
            address(100, 64, 0, 1), address(169, 254, 5, 1), address(172, 21, 0, 3), address(192, 168, 0, 1),
            address(192, 0, 2, 1), address(198, 18, 0, 1), address(203, 0, 113, 1), address(224, 1, 2, 3))) {
            assertFalse(PublicArticle.publicAddress(value))
        }
        fun v6(a: Int, b: Int, c: Int = 0, d: Int = 0) = InetAddress.getByAddress(
            byteArrayOf(a.toByte(), b.toByte(), c.toByte(), d.toByte()) + ByteArray(12))
        for (value in listOf(v6(0, 0), v6(0xfc, 0), v6(0xfe, 0x80), v6(0x20, 1, 13, 184),
            v6(0x20, 2), v6(0x3f, 0xff, 0))) assertFalse(PublicArticle.publicAddress(value))
        assertTrue(PublicArticle.publicAddress(v6(0x26, 0x06)))
        assertTrue(PublicArticle.publicAddress(address(93, 184, 216, 34)))
    }

    @Test fun htmlKeepsOnlyInertTextAndAllowsOmittedHeadClosure() {
        val page = html("""<head><title>Ignored</title><body>
            <nav>skip<nav>nested</nav>also ignored</nav>
            <main><p title="1 > 0">one &amp; two</p>
            <script>if (a < 0) doSomething();</script-other>not text</script>
            <img src="https://example.org"><p>&#x1F31E;&#33; &lt;b&gt;</p></main>
        """)
        assertEquals("one & two\n🌞! <b>", page.text)
        assertFalse(page.incomplete)
        assertFalse(page.clipped)
    }

    @Test fun malformedHtmlIndicatesOmittedContentAndNeverAddsScriptAsText() {
        for (suffix in listOf("<!-- open", "<p data-x='", "<style>hide", "<script>hide", "<nav>hide")) {
            val page = html("<p>keep</p>$suffix")
            assertEquals("keep", page.text)
            assertTrue(page.incomplete)
        }
        val page = html("<p>one</p><svg/><p>two</p>")
        assertEquals("one\ntwo", page.text)
        assertFalse(page.incomplete)
    }

    @Test fun selectionHonoursProjectSpaceAndCodePointBoundaries() {
        val page = html("<p>字🌞形</p>")
        assertNull(page.select(-1, 1, "sample"))
        assertNull(page.select(0, 2, "sample"))
        assertNull(page.select(2, 4, "sample"))
        assertNull(page.select(1, 3, "sample", limit = 1))
        assertEquals("🌞", page.select(1, 3, "sample", limit = 2)?.excerpt)
        assertNull(page.select(1, 3, " "))
        val long = html("一".repeat(23999) + "🌞")
        assertEquals(23999, long.text.length)
        assertTrue(long.clipped)
        assertNull(long.select(0, 4001, "sample", limit = 5000))
        assertEquals(4000, long.select(0, 4000, "sample")?.excerpt?.length)
    }

    @Test fun selectingAtTheCursorIncludesJustOneWholeParagraph() {
        val page = html("<p>first</p><p>🌞 solar</p><p>end</p>")
        assertEquals(0..4, page.paragraph(0))
        assertEquals(0..4, page.paragraph(5))
        val middle = requireNotNull(page.paragraph(7))
        assertEquals("🌞 solar", page.select(middle.first, middle.last + 1, "example")?.excerpt)
        assertEquals("end", page.text.substring(requireNotNull(page.paragraph(page.text.length))))
        assertNull(page.paragraph(-1))
        assertNull(page.paragraph(page.text.length + 1))
        val long = html("<p>" + "z".repeat(4001) + "</p><p>next</p>")
        val entire = requireNotNull(long.paragraph(2))
        assertNull(long.select(entire.first, entire.last + 1, "long"))
    }

    @Test fun binaryOversizeMalformedEncodingAndEmptyResponsesAreDistinct() {
        fun rejected(bytes: ByteArray, reason: ArticleFailure) {
            val failure = assertThrows(ArticleReadFailure::class.java) { PublicArticle.decode(address, bytes, false) }
            assertEquals(reason, failure.reason)
        }
        rejected(ByteArray(512 * 1024 + 1), ArticleFailure.SIZE)
        rejected(byteArrayOf(-61, 40), ArticleFailure.TYPE)
        rejected("a\u0000b".encodeToByteArray(), ArticleFailure.TYPE)
        rejected("  \n".encodeToByteArray(), ArticleFailure.EMPTY)
        assertEquals("<p>plain</p>", PublicArticle.decode(address, "<p>plain</p>".encodeToByteArray(), false).text)
    }

    @Test fun badStatusRedirectOrWrongFormatNeverReturnsAPreview() = runTest {
        suspend fun refused(code: Int, mime: String, reason: ArticleFailure, content: String = "sample",
            url: String = address.url.toString()) {
            val call = FakeCall { reply(code, mime, content, url) }
            val failure = runCatching { PublicArticle.fetch(address, call) }.exceptionOrNull()
            assertEquals(reason, (failure as? ArticleReadFailure)?.reason)
            assertEquals(1, call.enqueued)
        }
        refused(302, "text/html", ArticleFailure.REDIRECT)
        refused(200, "text/plain", ArticleFailure.REDIRECT, url = "https://example.org/other")
        refused(503, "text/html", ArticleFailure.STATUS)
        refused(200, "image/png", ArticleFailure.TYPE)
        refused(200, "text/html; charset=utf-16", ArticleFailure.TYPE)
        refused(200, "text/html", ArticleFailure.EMPTY, "<script>hidden</script>")
        refused(200, "text/plain", ArticleFailure.SIZE, "a".repeat(512 * 1024 + 1))
        val call = FakeCall { reply(200, "text/html; charset=utf-8", "<p>sample</p>") }
        assertEquals("sample", PublicArticle.fetch(address, call).text)
        assertEquals(1, call.enqueued)
    }

    @Test fun cancellationStopsCallAndIgnoresLateData() = runTest {
        val call = FakeCall()
        var preview: ArticlePreview? = null
        val reader = launch(start = CoroutineStart.UNDISPATCHED) { preview = PublicArticle.fetch(address, call) }
        reader.cancelAndJoin()
        assertTrue(reader.isCancelled)
        assertTrue(call.isCanceled())
        call.reply(200, "text/plain", "late")
        assertNull(preview)
        assertEquals(1, call.enqueued)
    }

    @Test fun timeoutCancelsAnUnresponsiveCallWithoutRetry() = runTest {
        val call = FakeCall()
        val failure = runCatching { PublicArticle.fetch(address, call, 100L) }.exceptionOrNull()
        assertEquals(ArticleFailure.TIMEOUT, (failure as? ArticleReadFailure)?.reason)
        assertTrue(call.isCanceled())
        assertEquals(1, call.enqueued)
    }

    private fun html(content: String) = PublicArticle.decode(address, content.encodeToByteArray(), true)

    private inner class FakeCall(private val answer: FakeCall.() -> Unit = {}) : Call {
        private lateinit var listener: Callback
        private var cancelled = false
        var enqueued = 0
        override fun request() = PublicArticle.request(address)
        override fun execute(): Response = error("async only")
        override fun enqueue(responseCallback: Callback) {
            enqueued++
            listener = responseCallback
            answer()
        }
        fun reply(code: Int, mime: String, content: String, url: String = address.url.toString()) {
            listener.onResponse(this, Response.Builder().code(code).message("fixture").protocol(Protocol.HTTP_1_1)
                .request(request().newBuilder().url(url).build()).body(content.toResponseBody(mime.toMediaType())).build())
        }
        override fun cancel() { cancelled = true }
        override fun isCanceled() = cancelled
        override fun isExecuted() = enqueued > 0
        override fun timeout() = Timeout.NONE
        override fun clone(): Call = error("no retries")
    }
}
