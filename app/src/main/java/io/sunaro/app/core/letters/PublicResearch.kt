// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.letters

import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.*
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler
import java.io.IOException
import java.io.StringReader
import java.util.concurrent.TimeUnit
import javax.xml.parsers.SAXParserFactory
import kotlin.coroutines.resumeWithException

private fun SAXParserFactory.secureFeature(feature: String, value: Boolean) {
    runCatching { setFeature(feature, value) }
}

private fun cleanFeedText(text: String): String = buildString(text.length) {
    var i = 0
    while (i < text.length) {
        val c = text[i]
        when {
            c.isHighSurrogate() -> {
                if (i + 1 < text.length && text[i + 1].isLowSurrogate()) {
                    val cp = Character.toCodePoint(c, text[i + 1])
                    val type = Character.getType(cp)
                    if (type != Character.FORMAT.toInt() && type != Character.CONTROL.toInt() &&
                        type != Character.LINE_SEPARATOR.toInt() && type != Character.PARAGRAPH_SEPARATOR.toInt()) {
                        append(c).append(text[i + 1])
                    }
                    i += 2
                } else i++
            }
            c.isLowSurrogate() -> i++
            c.category == CharCategory.FORMAT || isUnicodeSeparator(c) ->
                i++
            c.isISOControl() && c !in "\r\n\t" -> i++
            else -> {
                append(c)
                i++
            }
        }
    }
}

internal object PublicResearch {
    private val client by lazy {
        OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
            .retryOnConnectionFailure(false).callTimeout(15, TimeUnit.SECONDS).build()
    }
    private val serial = Mutex()
    private var lastPaper = 0L

    suspend fun search(words: String, papers: Boolean) = search(Lookup(words, papers)) { true }

    suspend fun search(query: Lookup, authorized: suspend () -> Boolean): List<Evidence> = withContext(Dispatchers.IO) {
        require(query.allowed())
        val (words, papers) = query
        fetch(Research.endpoint(words, papers), papers, authorized)
    }

    suspend fun latest(source: RevisionSource, authorized: suspend () -> Boolean): Evidence? =
        withContext(Dispatchers.IO) {
            fetch(source.endpoint(), source.papers, authorized).singleOrNull()?.takeIf(source::accepts)
        }

    private suspend fun fetch(endpoint: String, papers: Boolean, authorized: suspend () -> Boolean): List<Evidence> =
        serial.withLock {
            if (papers) {
                val now = System.nanoTime()
                if (lastPaper != 0L) delay(3100L - (now - lastPaper) / 1_000_000)
            }
            val request = Request.Builder().url(endpoint)
                .header("User-Agent", "Sunaro/1.0 (https://github.com/JumpTea/Sunaro)").build()
            // A project can be removed or paused while waiting for the queue or site limit.
            check(authorized())
            currentCoroutineContext().ensureActive()
            if (papers) lastPaper = System.nanoTime()
            val raw = read(request)
            if (papers) parseFeed(raw) else Research.wiki(raw, request.url.host)
        }

    private suspend fun read(request: Request): String = suspendCancellableCoroutine { continuation ->
        val call = client.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        if (!continuation.isActive) return@suspendCancellableCoroutine
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) continuation.resumeWithException(e)
            }
            override fun onResponse(call: Call, response: Response) {
                if (!continuation.isActive) {
                    response.close()
                    return
                }
                val result = runCatching {
                    response.use {
                        check(it.isSuccessful)
                        val source = requireNotNull(it.body).source()
                        check(!source.request(262145L))
                        source.readByteArray().decodeToString(throwOnInvalidSequence = true)
                    }
                }
                if (continuation.isActive) continuation.resumeWith(result)
            }
        })
    }

    fun parseFeed(raw: String): List<Evidence> {
        require(!raw.contains("<!DOCTYPE", true) && !raw.contains("<!ENTITY", true))
        val rows = mutableListOf<Evidence>()
        val factory = SAXParserFactory.newInstance().apply {
            isNamespaceAware = true
            secureFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            secureFeature("http://xml.org/sax/features/external-general-entities", false)
            secureFeature("http://xml.org/sax/features/external-parameter-entities", false)
            secureFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
        }
        val parser = factory.newSAXParser()
        try {
            parser.parse(InputSource(StringReader(raw)), object : DefaultHandler() {
                val fields = mutableMapOf<String, String>()
                val text = StringBuilder()
                var inside = false
                var field: String? = null
                override fun startElement(uri: String, local: String, qName: String, attrs: Attributes) {
                    if (local == "entry") {
                        fields.clear()
                        text.clear()
                        field = null
                        inside = true
                    } else if (inside && local in listOf("id", "title", "summary")) {
                        text.clear()
                        field = local
                    }
                }
                override fun characters(ch: CharArray, start: Int, length: Int) {
                    if (inside && field != null) text.append(ch, start, length)
                }
                override fun endElement(uri: String, local: String, qName: String) {
                    if (!inside) return
                    if (local in listOf("id", "title", "summary") && field == local) {
                        fields[local] = cleanFeedText(text.toString())
                        field = null
                        text.clear()
                    } else if (local == "entry") {
                        inside = false
                        field = null
                        val id = fields["id"].orEmpty()
                        if (id.contains("/api/errors")) return
                        if (rows.size < 3) Research.paper(id, fields["title"].orEmpty(),
                            fields["summary"].orEmpty())?.let { rows.add(it) }
                    }
                }
            })
        } catch (failure: org.xml.sax.SAXException) {
            throw IllegalArgumentException("Invalid feed", failure)
        } catch (failure: IOException) {
            throw IllegalArgumentException("Invalid feed", failure)
        }
        return rows
    }
}
