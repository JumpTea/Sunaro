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
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = continuation.resumeWithException(e)
            override fun onResponse(call: Call, response: Response) {
                val result = runCatching {
                    response.use {
                        check(it.isSuccessful)
                        val source = requireNotNull(it.body).source()
                        check(!source.request(262145L))
                        source.readByteArray().decodeToString(throwOnInvalidSequence = true)
                    }
                }
                continuation.resumeWith(result)
            }
        })
    }

    fun parseFeed(raw: String): List<Evidence> {
        require(!raw.contains("<!DOCTYPE", true) && !raw.contains("<!ENTITY", true))
        val rows = mutableListOf<Evidence>()
        val parser = SAXParserFactory.newInstance().apply { isNamespaceAware = true }.newSAXParser()
        parser.parse(InputSource(StringReader(raw)), object : DefaultHandler() {
            val fields = mutableMapOf<String, String>()
            val text = StringBuilder()
            var inside = false
            override fun startElement(uri: String, local: String, qName: String, attrs: Attributes) {
                text.clear()
                if (local == "entry") {
                    fields.clear()
                    inside = true
                }
            }
            override fun characters(ch: CharArray, start: Int, length: Int) {
                text.append(ch, start, length)
            }
            override fun endElement(uri: String, local: String, qName: String) {
                if (!inside) return
                if (local in listOf("id", "title", "summary")) fields[local] = text.toString()
                if (local == "entry") {
                    inside = false
                    val id = fields["id"].orEmpty()
                    check(!id.contains("/api/errors"))
                    if (rows.size < 3) Research.paper(id, fields["title"].orEmpty(),
                        fields["summary"].orEmpty())?.let { rows.add(it) }
                }
            }
        })
        return rows
    }
}
