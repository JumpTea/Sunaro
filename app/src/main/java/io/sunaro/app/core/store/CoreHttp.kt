// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.store

import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Shared base [OkHttpClient] so Brain SSE, Voice ASR/TTS, Home Assistant, and Webhook
 * reuse a single dispatcher thread pool and HTTP/2 connection pool.
 */
object CoreHttp {
    internal fun sameSecureOrigin(brain: String, endpoint: String): Boolean {
        val a = brain.toHttpUrlOrNull() ?: return false
        val b = endpoint.toHttpUrlOrNull() ?: return false
        return a.isHttps && b.isHttps && a.host == b.host && a.port == b.port
    }

    val shared: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .dns(StartupDns())
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    fun client(connectSec: Long, readSec: Long): OkHttpClient {
        require(connectSec >= 0L && readSec >= 0L) { "timeout < 0" }
        require(connectSec <= MAX_TIMEOUT_SECONDS && readSec <= MAX_TIMEOUT_SECONDS) { "timeout too large" }
        return shared.newBuilder()
            .connectTimeout(connectSec, TimeUnit.SECONDS)
            .readTimeout(readSec, TimeUnit.SECONDS)
            .build()
    }

    private const val MAX_TIMEOUT_SECONDS = Int.MAX_VALUE / 1000L
}

suspend fun Call.awaitResponse(): Response = awaitResponse { enqueue -> enqueue(); true }

/** A guarded caller can decline enqueue after constructing the request and before any I/O. */
internal suspend fun Call.awaitResponse(dispatch: (enqueue: () -> Unit) -> Boolean): Response =
    suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation { runCatching { cancel() } }
        val callback = object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) cont.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                if (cont.isActive) {
                    cont.resume(response) { runCatching { response.close() } }
                } else {
                    runCatching { response.close() }
                }
            }
        }
        val sent = dispatch { if (cont.isActive) enqueue(callback) }
        if (!sent && cont.isActive) cont.resumeWithException(IOException("请求授权已变更"))
    }
