// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.connectors.oauth

import java.io.Closeable
import java.io.IOException
import java.net.BindException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Single-use, IPv4 loopback only. Never redirect the authorization code to another app. */
internal class ConnectorLoopbackCallback(preferredPort: Int = DEFAULT_PORT) : Closeable {
    private val server = try {
        bind(preferredPort)
    } catch (_: BindException) {
        bind(0)
    }
    private val host = "127.0.0.1:" + server.localPort
    val redirect = "http://$host/oauth/callback"

    override fun close() = server.close()

    suspend fun await(request: OAuthAuthorizationRequest): String {
        require(request.redirectUri == redirect)
        while (true) {
            currentCoroutineContext().ensureActive()
            val socket = try { server.accept() } catch (_: SocketTimeoutException) { continue }
            socket.use {
                val uri = try { read(it, request) } catch (_: IOException) { null }
                val status = if (uri != null) "200 OK" else "400 Bad Request"
                val body = if (uri != null) PAGE else byteArrayOf()
                val size = body.size
                val head = "HTTP/1.1 $status\r\nContent-Type: text/html; charset=utf-8\r\n" +
                    "Cache-Control: no-store\r\nReferrer-Policy: no-referrer\r\nConnection: close\r\n" +
                    "Content-Security-Policy: default-src 'none'; style-src 'unsafe-inline'; script-src 'unsafe-inline'; " +
                    "base-uri 'none'; frame-ancestors 'none'; form-action 'none'\r\n" +
                    "X-Content-Type-Options: nosniff\r\nContent-Length: $size\r\n\r\n"
                runCatching { it.getOutputStream().write(head.toByteArray() + body) }
                if (uri != null) return uri
            }
        }
    }

    private suspend fun read(socket: Socket, request: OAuthAuthorizationRequest): String? {
        socket.soTimeout = 600
        val input = socket.getInputStream().buffered()
        val headers = StringBuilder()
        val start = System.nanoTime()
        while (headers.length < 16_384) {
            currentCoroutineContext().ensureActive()
            if (System.nanoTime() - start > 1_500_000_000L) return null
            val byte = input.read()
            if (byte !in 32..126 && byte != 10 && byte != 13 && byte != 9) return null
            headers.append(byte.toChar())
            if (byte == 10 && headers.endsWith("\r\n\r\n")) break
        }
        if (!headers.endsWith("\r\n\r\n")) return null
        val lines = headers.toString().split("\r\n")
        val hostLine = lines.singleOrNull { it.startsWith("Host:", ignoreCase = true) } ?: return null
        if (hostLine.substringAfter(':').trim() != host) return null
        val parts = lines.first().split(' ')
        if (parts.size != 3 || parts[0] != "GET" || parts[2] !in setOf("HTTP/1.0", "HTTP/1.1")) return null
        val target = parts[1]
        if (!target.startsWith("/oauth/callback?") || '#' in target) return null
        val callback = "http://$host$target"
        if (callback.length > 8192 || runCatching { java.net.URI(callback) }.isFailure) return null
        val pairs = parseOAuthQuery(target.substringAfter('?')) ?: return null
        val state = pairs.singleOrNull { it.first == "state" }?.second ?: return null
        if (!OAuthPkce.constantTimeEquals(request.state, state)) return null
        val codes = pairs.filter {
            it.first == "code" || it.first == "authCode" && request.connectorId == ConnectorCatalog.DINGTALK
        }
        val errors = pairs.filter { it.first == "error" }
        if (codes.size + errors.size != 1 || pairs.count { it.first == "error_description" } > 1) return null
        if (codes.any { it.second.length !in 1..4096 || it.second.any { c -> c.code !in 33..126 } }) return null
        if (errors.any { !Regex("[a-z][a-z0-9_]{0,63}").matches(it.second) }) return null
        return callback
    }

    companion object {
        private const val DEFAULT_PORT = 43821
        const val DEFAULT_REDIRECT = "http://127.0.0.1:$DEFAULT_PORT/oauth/callback"
        private val loopback = Regex("""http://127\.0\.0\.1:([1-9]\d{3,4})/oauth/callback""")

        fun port(uri: String): Int? = loopback.matchEntire(uri)?.groupValues?.get(1)?.toInt()?.takeIf { it <= 65535 }

        fun allowedRedirect(uri: String?): Boolean =
            uri != null && (uri == ConnectorCatalog.CALLBACK_URI_EXAMPLE || port(uri) != null)

        private fun bind(port: Int) = ServerSocket(port, 4, InetAddress.getByName("127.0.0.1")).apply {
            soTimeout = 250
        }

        private val PAGE = """
            <!doctype html><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
            <title>Sunaro</title><style>body{font:18px system-ui;text-align:center;margin:23vh auto;color:#252525}
            a{display:inline-block;background:#202020;color:white;padding:14px 24px;border-radius:32px;text-decoration:none}</style>
            <h1>Sunaro</h1><p>请在应用内查看授权结果<br>Check the authorization result in the app.</p>
            <a href="sunaro://oauth/callback">返回 Sunaro · Return to Sunaro</a>
            <script>history.replaceState(null,"","/oauth/callback");setTimeout(()=>window.close(),900)</script>
        """.trimIndent().toByteArray()
    }
}
