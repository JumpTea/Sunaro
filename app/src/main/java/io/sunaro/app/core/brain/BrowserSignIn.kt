// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.brain

import java.io.Closeable
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Only for providers supporting browser authorization and a dynamic loopback redirect. */
internal class BrowserSignIn(private val returnPage: String = "") {
    private val running = AtomicBoolean()

    class Denied : IllegalStateException()

    interface Provider<T> {
        val authorizationOrigin: HttpUrl
        val authorizationLifetimeMs: Long get() = Long.MAX_VALUE
        suspend fun cancel(verifier: String) = Unit
        suspend fun begin(redirect: String, state: String, challengeS256: String): HttpUrl
        suspend fun exchange(redirect: String, code: String, verifier: String): T
    }

    suspend fun <T> signIn(
        provider: Provider<T>,
        timeoutMs: Long = 120_000,
        openBrowser: suspend (HttpUrl) -> Unit
    ): T {
        check(running.compareAndSet(false, true)) { "已有登录请求" }
        try {
            // Auth timeouts must use real time even if the caller runs on a virtual-time test scheduler.
            return withContext(Dispatchers.IO) {
                withTimeout(timeoutMs) {
                    val origin = provider.authorizationOrigin
                    require(origin.isHttps && origin.encodedPath == "/" && origin.query == null &&
                        origin.username.isEmpty() && origin.password.isEmpty() && origin.fragment == null)
                    val random = SecureRandom()
                    val encode = Base64.getUrlEncoder().withoutPadding()
                    fun nonce() = encode.encodeToString(ByteArray(32).also(random::nextBytes))
                    val verifier = nonce()
                    val challenge = encode.encodeToString(MessageDigest.getInstance("SHA-256")
                        .digest(verifier.toByteArray(Charsets.US_ASCII)))
                    val state = nonce()
                    try {
                        Callback(returnPage.toByteArray(Charsets.UTF_8)).use { callback ->
                            val url = provider.begin(callback.redirect, state, challenge)
                            require(url.isHttps && url.host == origin.host && url.port == origin.port &&
                                url.username.isEmpty() && url.password.isEmpty() && url.fragment == null)
                            withTimeout(minOf(provider.authorizationLifetimeMs, timeoutMs)) {
                                ensureActive()
                                openBrowser(url)
                                val code = callback.await(state)
                                callback.close()
                                ensureActive()
                                provider.exchange(callback.redirect, code, verifier)
                            }
                        }
                    } catch (error: Exception) {
                        withContext(NonCancellable) {
                            try {
                                provider.cancel(verifier)
                            } catch (_: Exception) {
                                // Preserve the primary failure or cancellation.
                            }
                        }
                        throw error
                    }
                }
            }
        } finally {
            running.set(false)
        }
    }

    private class Callback(private val returnPage: ByteArray) : Closeable {
        private val server = ServerSocket(0, 2, InetAddress.getByName("127.0.0.1")).apply { soTimeout = 200 }
        private val host = "127.0.0.1:${server.localPort}"
        val redirect = "http://$host/oauth/callback"
        override fun close() = server.close()

        suspend fun await(state: String): String {
            while (true) {
                currentCoroutineContext().ensureActive()
                val socket = try { server.accept() } catch (_: SocketTimeoutException) { continue }
                socket.use {
                    val params = try { read(it, state) } catch (_: java.io.IOException) { null }
                    val codes = params?.queryParameterValues("code").orEmpty()
                    val errors = params?.queryParameterValues("error").orEmpty()
                    val code = codes.singleOrNull()?.takeIf { value ->
                        value.length in 1..4096 && value.all { it.code in 33..126 }
                    }
                    val denied = codes.isEmpty() && !errors.singleOrNull().isNullOrBlank()
                    val valid = denied || (errors.isEmpty() && code != null)
                    val status = if (valid) "200 OK" else "400 Bad Request"
                    // Never echo URL parameters, even when the user denies access.
                    val body = if (valid) returnPage else ByteArray(0)
                    runCatching {
                        it.getOutputStream().write(("HTTP/1.1 $status\r\nContent-Type: text/html; charset=utf-8\r\n" +
                            "Cache-Control: no-store\r\nReferrer-Policy: no-referrer\r\nConnection: close\r\n" +
                            "Content-Security-Policy: default-src 'none'; style-src 'unsafe-inline'; " +
                            "frame-ancestors 'none'; base-uri 'none'; form-action 'none'\r\n" +
                            "X-Content-Type-Options: nosniff\r\n" +
                            "Content-Length: ${body.size}\r\n\r\n").toByteArray(Charsets.UTF_8) + body)
                    }
                    if (denied) throw Denied()
                    if (valid) return requireNotNull(code)
                }
            }
        }

        private suspend fun read(socket: Socket, state: String): HttpUrl? {
            socket.soTimeout = 500
            val input = socket.getInputStream().buffered()
            val headers = StringBuilder()
            while (headers.length < 8192) {
                currentCoroutineContext().ensureActive()
                val ch = input.read()
                if (ch < 0) return null
                headers.append(ch.toChar())
                if (ch == 10 && headers.endsWith("\r\n\r\n")) break
            }
            if (!headers.endsWith("\r\n\r\n")) return null
            val lines = headers.toString().split("\r\n")
            val parts = lines.first().split(' ')
            if (parts.size != 3 || parts[0] != "GET" || !parts[1].startsWith("/oauth/callback?")) return null
            val header = lines.singleOrNull { it.startsWith("Host:", ignoreCase = true) } ?: return null
            if (header.substringAfter(':').trim() != host) return null
            val url = "http://$host${parts[1]}".toHttpUrlOrNull() ?: return null
            val received = url.queryParameterValues("state").singleOrNull() ?: return null
            if (url.fragment != null || !MessageDigest.isEqual(state.toByteArray(), received.toByteArray())) return null
            return url
        }
    }
}
