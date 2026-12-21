// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.letters

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.IOException
import java.io.InterruptedIOException
import java.net.InetAddress
import java.net.Proxy
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resumeWithException

/** A page is entered directly by the person reviewing it. No model creates a page request. */
internal class ArticleAddress private constructor(val url: HttpUrl) {
    companion object {
        private val hostLabel = Regex("""[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?""")
        private val token = Regex("""[a-zA-Z0-9_-]{32,}|\b[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}\b""")
        private val authRoute = Regex(
            """(?:log-?in|sign-?in|logout|auth|oauth2?|sso|authorize|reset-password|password|session|token|api[-_]?key)(?:\.(?:php|html?|aspx?))?""",
            RegexOption.IGNORE_CASE
        )
        private val dotSegment = Regex("""(?:^|/)(?:\.|%2[eE]){1,2}(?:/|$)""")
        private val local = setOf("local", "localhost", "lan", "home", "internal", "invalid", "test",
            "example", "onion", "arpa", "corp")
        private fun String.hidden(extra: String): Boolean {
            var i = 0
            while (i < length) {
                val c = this[i]
                when {
                    c.isHighSurrogate() -> {
                        if (i + 1 >= length || !this[i + 1].isLowSurrogate()) return true
                        val cp = Character.toCodePoint(c, this[i + 1])
                        val type = Character.getType(cp)
                        if (type == Character.FORMAT.toInt() || type == Character.CONTROL.toInt() ||
                            Character.isWhitespace(cp)) return true
                        i += 2
                    }
                    c.isLowSurrogate() -> return true
                    c.isWhitespace() || c.isISOControl() || c.category == CharCategory.FORMAT || c in extra ->
                        return true
                    else -> i++
                }
            }
            return false
        }
        fun parse(value: String): ArticleAddress? {
            if (value.length !in 10..640 || !value.startsWith("https://") ||
                value.hidden("\\@?#")) return null
            val rawHost = value.removePrefix("https://").substringBefore('/')
            if (rawHost.any { it.code > 127 || it == '%' || it == ':' } ||
                dotSegment.containsMatchIn(value.substringAfter("://"))) return null
            val url = value.toHttpUrlOrNull() ?: return null
            // An admitted URL must remain valid after canonicalization and persistence with the excerpt.
            if (url.toString().length > 640 || !url.isHttps || url.port != 443 ||
                url.host != rawHost.lowercase() || url.host.length > 253 ||
                url.username.isNotEmpty() || url.password.isNotEmpty() || url.query != null || url.fragment != null)
                return null
            val parts = url.host.split('.')
            if (parts.size < 2 || parts.any { !hostLabel.matches(it) || it.startsWith("xn--") ||
                    token.containsMatchIn(it) || authRoute.matches(it) } ||
                parts.last().length < 2 || !parts.last().all { it in 'a'..'z' } || parts.last() in local) return null
            if (url.pathSegments.any { segment ->
                authRoute.matches(segment) || token.containsMatchIn(segment) ||
                    segment.hidden("/\\@?#;=&%\uFFFD")
            }) return null
            return ArticleAddress(url)
        }
    }
}

internal data class ArticlePreview(
    val address: ArticleAddress, val text: String, val clipped: Boolean, val incomplete: Boolean = false,
    val links: List<ArticleAddress> = emptyList(),
    val candidates: List<ArticleAddress> = emptyList()
) {
    /** One-tap selection must never truncate a paragraph, even when little space remains. */
    fun paragraph(cursor: Int): IntRange? {
        if (cursor !in 0..text.length || text.isEmpty()) return null
        val start = text.lastIndexOf('\n', cursor - 1) + 1
        val end = text.indexOf('\n', cursor).takeIf { it != -1 } ?: text.length
        return (start until end).takeIf { start < end && text.substring(start, end).isNotBlank() }
    }

    fun select(start: Int, end: Int, label: String, limit: Int = 4000): Evidence? {
        if (start !in text.indices || end !in (start + 1)..text.length || end - start > minOf(4000, limit) ||
            text[start].isLowSurrogate() || text[end - 1].isHighSurrogate()) return null
        val title = label.trim()
        val excerpt = text.substring(start, end).trim()
        if (!LetterPolicy.wellFormed(title) || !LetterPolicy.wellFormed(excerpt)) return null
        return Evidence(title, excerpt, address.url.toString(), article = true).takeIf { it.valid }
    }
}

internal enum class ArticleFailure { ADDRESS, REDIRECT, STATUS, TYPE, SIZE, EMPTY, TIMEOUT }
internal class ArticleReadFailure(val reason: ArticleFailure) : IOException()

internal object PublicArticle {
    private const val BYTE_LIMIT = 512 * 1024
    private const val CHAR_LIMIT = 24000

    private val client by lazy {
        OkHttpClient.Builder()
            .proxy(Proxy.NO_PROXY)
            .dns(object : Dns {
                override fun lookup(hostname: String): List<InetAddress> {
                    val addresses = Dns.SYSTEM.lookup(hostname)
                    if (addresses.isEmpty()) throw UnknownHostException()
                    if (!addresses.all(::publicAddress)) throw ArticleReadFailure(ArticleFailure.ADDRESS)
                    return addresses
                }
            })
            .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(true)
            .addNetworkInterceptor { chain ->
                val request = chain.request()
                // Never let an HTTP follow-up consume a second request, even for Retry-After: 0.
                if (request.tag(AtomicBoolean::class.java)?.compareAndSet(false, true) != true)
                    throw ArticleReadFailure(ArticleFailure.STATUS)
                chain.proceed(request)
            }
            .callTimeout(15, TimeUnit.SECONDS).build()
    }

    internal fun publicAddress(address: InetAddress): Boolean {
        if (address.isAnyLocalAddress || address.isLoopbackAddress || address.isLinkLocalAddress ||
            address.isSiteLocalAddress || address.isMulticastAddress) return false
        val bytes = address.address.map { it.toInt() and 255 }
        val a = bytes[0]
        val b = bytes[1]
        if (bytes.size == 16) {
            // Only native global unicast. Exclude transition and documentation prefixes.
            return a in 0x20..0x3f && !(a == 0x3f && b == 0xff && bytes[2] < 16) && !(a == 0x20 && (b == 2 ||
                b == 1 && (bytes[2] <= 1 || bytes[2] == 13 && bytes[3] == 184)))
        }
        return bytes.size == 4 && a in 1..223 && !(a == 100 && b in 64..127) &&
            !(a == 192 && (b == 0 || b == 88 && bytes[2] == 99)) &&
            !(a == 198 && (b in 18..19 || b == 51 && bytes[2] == 100)) &&
            !(a == 203 && b == 0 && bytes[2] == 113)
    }

    internal fun request(address: ArticleAddress): Request =
        Request.Builder().url(address.url).tag(AtomicBoolean::class.java, AtomicBoolean())
            .header("User-Agent", "Sunaro/1.0 (https://github.com/JumpTea/Sunaro)")
            .header("Accept", "text/html, text/plain")
            .header("Cache-Control", "no-store")
            .build()

    suspend fun read(address: ArticleAddress): ArticlePreview = withContext(Dispatchers.IO) {
        ensureActive()
        fetch(address, client.newCall(request(address)))
    }

    internal suspend fun fetch(address: ArticleAddress, call: Call, timeout: Long = 15000): ArticlePreview =
        withTimeoutOrNull(timeout) { awaitPage(address, call) } ?: throw ArticleReadFailure(ArticleFailure.TIMEOUT)

    private suspend fun awaitPage(address: ArticleAddress, call: Call): ArticlePreview =
        suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { call.cancel() }
            if (!continuation.isActive) return@suspendCancellableCoroutine
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) = continuation.resumeWithException(
                    if (e is InterruptedIOException) ArticleReadFailure(ArticleFailure.TIMEOUT) else e
                )
                override fun onResponse(call: Call, response: Response) {
                    if (!continuation.isActive) {
                        response.body?.close()
                        return
                    }
                    val result = runCatching {
                        val body = response.body ?: throw ArticleReadFailure(ArticleFailure.EMPTY)
                        body.use {
                            if (response.request.url != address.url || response.isRedirect)
                                throw ArticleReadFailure(ArticleFailure.REDIRECT)
                            if (response.code != 200) throw ArticleReadFailure(ArticleFailure.STATUS)
                            val type = body.contentType() ?: throw ArticleReadFailure(ArticleFailure.TYPE)
                            if (type.type != "text" || type.subtype !in setOf("html", "plain") ||
                                type.parameter("charset")?.lowercase()?.let { name ->
                                    name !in setOf("utf-8", "utf8", "us-ascii")
                                } == true) throw ArticleReadFailure(ArticleFailure.TYPE)
                            val source = body.source()
                            if (source.request(BYTE_LIMIT + 1L)) throw ArticleReadFailure(ArticleFailure.SIZE)
                            decode(address, source.readByteArray(), type.subtype == "html")
                        }
                    }
                    continuation.resumeWith(result)
                }
            })
        }

    internal fun decode(address: ArticleAddress, bytes: ByteArray, html: Boolean): ArticlePreview {
        if (bytes.size > BYTE_LIMIT) throw ArticleReadFailure(ArticleFailure.SIZE)
        val raw = try {
            bytes.decodeToString(throwOnInvalidSequence = true)
        } catch (_: java.nio.charset.CharacterCodingException) {
            throw ArticleReadFailure(ArticleFailure.TYPE)
        }
        if ('\u0000' in raw) throw ArticleReadFailure(ArticleFailure.TYPE)
        val links = linkedMapOf<HttpUrl, ArticleAddress>()
        var attempts = 0
        val extraction = if (html) ArticleText.extract(raw) { tag ->
            if (attempts++ < 128 && links.size < 48) PageResearch.resolve(address, tag, allowCandidate = true)?.let { links[it.url] = it }
        } else null
        val text = sanitizeVisibleText(extraction?.text ?: raw)
            .filterNot { isUnicodeSeparator(it) }.trim()
        if (text.isEmpty()) throw ArticleReadFailure(ArticleFailure.EMPTY)
        return ArticlePreview(address, text.take(CHAR_LIMIT).dropLastWhile { it.isHighSurrogate() },
            text.length > CHAR_LIMIT, incomplete = extraction?.incomplete == true, links = links.values.filter { it.url.host == address.url.host },
            candidates = links.values.filter { it.url.host != address.url.host })
    }
}
