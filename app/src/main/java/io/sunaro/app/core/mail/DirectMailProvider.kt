// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.mail

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.Base64
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import kotlin.coroutines.resume

internal enum class MailService(val domain: String) {
    QQ("qq.com"), NETEASE("163.com");

    companion object {
        private val address = Regex("[a-z0-9][a-z0-9._-]{0,63}@(qq|163)\\.com")
        fun resolve(value: String): MailService? {
            if (!address.matches(value) || ".." in value || ".@" in value) return null
            return entries.firstOrNull { value.endsWith("@${it.domain}") }
        }
    }
}

internal enum class MailChannel(val prefix: String, val port: Int) {
    IMAP("imap", 993), SMTP("smtp", 465)
}

internal enum class MailCheck { OK, REJECTED, NETWORK, TLS, UNSUPPORTED }

internal data class InboxCount(val total: Long, val unread: Long, val uidValidity: Long, val uidNext: Long)
internal data class InboxResult(val check: MailCheck, val count: InboxCount? = null)

internal fun interface MailProvider {
    suspend fun evidence(account: MailAccount, code: String, operation: String, recipient: String): SentEvidence =
        SentEvidence.UNAVAILABLE
    suspend fun upload(account: MailAccount, message: MailSubmission, code: String) = RemoteDraft.REFUSED
    suspend fun send(message: MailSubmission, code: String): Delivery = Delivery.NOT_SENT
    suspend fun parts(account: MailAccount, code: String, header: InboxHeader): MailParts =
        MailParts(MailCheck.UNSUPPORTED)
    suspend fun part(account: MailAccount, code: String, header: InboxHeader, part: MailPart): MailBody =
        MailBody(MailCheck.UNSUPPORTED)
    suspend fun body(account: MailAccount, code: String, header: InboxHeader): MailBody =
        MailBody(MailCheck.UNSUPPORTED)
    suspend fun arrivals(account: MailAccount, code: String, since: Long, validity: Long, after: Long) =
        MailArrivals(MailCheck.UNSUPPORTED)
    suspend fun search(account: MailAccount, code: String, query: InboxSearch): InboxPage =
        InboxPage(MailCheck.UNSUPPORTED)
    suspend fun refresh(account: MailAccount, code: String, cached: List<InboxHeader>): InboxPage =
        page(account, code, null)
    suspend fun page(account: MailAccount, code: String, cursor: InboxCursor?): InboxPage =
        InboxPage(MailCheck.UNSUPPORTED)
    suspend fun inbox(address: String, code: String): InboxResult = InboxResult(MailCheck.UNSUPPORTED)
    suspend fun check(channel: MailChannel, address: String, code: String): MailCheck
}

internal fun sendFailure(transmitting: Boolean): Delivery = if (transmitting) Delivery.UNKNOWN else Delivery.NOT_SENT

/**
 * Once the SMTP client has started writing the DATA command it can no longer prove that no message
 * was accepted. Mark the send as uncertain before any DATA bytes reach the socket so a concurrent
 * timeout/IO failure can never be classified as a safe, retryable NOT_SENT.
 */
internal class DataWatchOutputStream(private val delegate: OutputStream, private val onData: () -> Unit) : OutputStream() {
    private val pattern = "DATA\r\n".toByteArray(Charsets.US_ASCII)
    private var matched = 0
    private var fired = false

    private fun observe(byte: Int) {
        if (fired) return
        val value = byte and 0xFF
        if (value == pattern[matched].toInt() and 0xFF) {
            matched++
            if (matched == pattern.size) {
                fired = true
                matched = 0
                onData()
            }
        } else {
            matched = if (value == pattern[0].toInt() and 0xFF) 1 else 0
        }
    }

    override fun write(b: Int) {
        observe(b)
        delegate.write(b)
    }

    override fun write(b: ByteArray, off: Int, len: Int) {
        if (off < 0 || len < 0 || off > b.size - len) throw IndexOutOfBoundsException()
        if (!fired) {
            var index = off
            val end = off + len
            while (index < end) {
                observe(b[index].toInt())
                if (fired) break
                index++
            }
        }
        delegate.write(b, off, len)
    }

    override fun flush() = delegate.flush()
    override fun close() = delegate.close()
}

/** Fixed TLS endpoints. Explicit draft uploads, no redirects or plaintext fallback. */
internal object DirectMailProvider : MailProvider {
    override suspend fun check(channel: MailChannel, address: String, code: String) =
        request(channel, address, code, { it }) { MailCheck.OK }

    override suspend fun inbox(address: String, code: String) = request(MailChannel.IMAP, address, code, { InboxResult(it) }) { status() }

    override suspend fun evidence(account: MailAccount, code: String, operation: String, recipient: String) =
        request(MailChannel.IMAP, account.address, code, { SentEvidence.UNAVAILABLE }) {
            checkSent(account, operation, recipient)
        }

    override suspend fun upload(account: MailAccount, message: MailSubmission, code: String) =
        request(MailChannel.IMAP, account.address, code, { RemoteDraft.UNKNOWN }) { appendDraft(account, message) }

    override suspend fun send(message: MailSubmission, code: String): Delivery {
        val transmitting = AtomicBoolean(false)
        return request(MailChannel.SMTP, message.sender, code,
            failure = { sendFailure(transmitting.get()) },
            watchData = { transmitting.set(true) }
        ) { submit(message) { transmitting.set(true) } }
    }

    override suspend fun parts(account: MailAccount, code: String, header: InboxHeader) =
        request(MailChannel.IMAP, account.address, code, { MailParts(it) }) { listParts(account, header) }

    override suspend fun part(account: MailAccount, code: String, header: InboxHeader, part: MailPart) =
        request(MailChannel.IMAP, account.address, code, { MailBody(it) }) { readPart(account, header, part) }

    override suspend fun body(account: MailAccount, code: String, header: InboxHeader) =
        request(MailChannel.IMAP, account.address, code, { MailBody(it) }) { readBody(account, header) }

    override suspend fun arrivals(account: MailAccount, code: String, since: Long, validity: Long, after: Long) =
        request(MailChannel.IMAP, account.address, code, { MailArrivals(it) }) {
            readArrivals(account, since, validity, after)
        }

    override suspend fun search(account: MailAccount, code: String, query: InboxSearch) =
        request(MailChannel.IMAP, account.address, code, { InboxPage(it) }) { readPage(account, null, query) }

    override suspend fun refresh(account: MailAccount, code: String, cached: List<InboxHeader>) =
        request(MailChannel.IMAP, account.address, code, { InboxPage(it) }) { readPage(account, null, cached = cached) }

    override suspend fun page(account: MailAccount, code: String, cursor: InboxCursor?) =
        request(MailChannel.IMAP, account.address, code, { InboxPage(it) }) { readPage(account, cursor) }

    private suspend fun <T : Any> request(
        channel: MailChannel, address: String, code: String, failure: (MailCheck) -> T,
        watchData: (() -> Unit)? = null, action: MailExchange.() -> T
    ): T {
        val service = requireNotNull(MailService.resolve(address))
        require(validMailCode(code))
        val host = "${channel.prefix}.${service.domain}"
        val result = withTimeoutOrNull(15_000) {
            withContext(Dispatchers.IO) {
                suspendCancellableCoroutine { continuation ->
                    val raw = Socket()
                    continuation.invokeOnCancellation { runCatching { raw.close() } }
                    val outcome = try {
                        raw.use {
                            raw.connect(InetSocketAddress(host, channel.port), 6_000)
                            val factory = SSLSocketFactory.getDefault() as SSLSocketFactory
                            (factory.createSocket(raw, host, channel.port, true) as SSLSocket).use { tls ->
                                tls.soTimeout = 6_000
                                tls.sslParameters = tls.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
                                tls.startHandshake()
                                var armed = false
                                val output = watchData?.let { watch ->
                                    DataWatchOutputStream(tls.outputStream) { if (armed) watch() }
                                } ?: tls.outputStream
                                val exchange = MailExchange(BufferedInputStream(tls.inputStream), output)
                                val auth = exchange.authenticate(channel, address, code)
                                if (auth == MailCheck.OK) {
                                    armed = true
                                    exchange.action()
                                } else failure(auth)
                            }
                        }
                    } catch (_: SSLException) {
                        failure(MailCheck.TLS)
                    } catch (_: IOException) {
                        failure(MailCheck.NETWORK)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        failure(MailCheck.NETWORK)
                    }
                    if (continuation.isActive) continuation.resume(outcome)
                }
            }
        }
        return result ?: failure(MailCheck.NETWORK)
    }
}

internal fun validMailCode(code: String) = code.length in 8..128 &&
    code.all { it in '!'..'~' } && code.any { it !in '0'..'9' }

internal class MailExchange(private val input: InputStream, private val output: OutputStream) {
    private var remaining = 32_768

    fun literal(size: Int): ByteArray {
        if (size !in 0..65_537 || size > remaining) throw IOException()
        remaining -= size
        val bytes = ByteArray(size)
        var offset = 0
        while (offset < size) {
            val n = input.read(bytes, offset, size - offset)
            if (n <= 0) throw IOException()
            offset += n
        }
        return bytes
    }

    fun startPage() { remaining = 196_608 }

    // The search parser has its own 65,536-UID bound, separate from the header byte budget.
    fun readSearchUids(total: Long, oldestFirst: Boolean = false) = parseSearchUids(total, oldestFirst) { input.read() }

    fun line(limit: Int = 4096): String {
        if (limit < 0) throw IOException()
        return buildString {
            while (true) {
                if (remaining <= 0) throw IOException()
                remaining--
                val byte = input.read()
                if (byte < 0) throw IOException()
                if (byte == 13) {
                    if (input.read() != 10) throw IOException()
                    return@buildString
                }
                if (byte == 10 || byte == 0) throw IOException()
                if (length >= limit) throw IOException()
                append(byte.toChar())
            }
        }
    }

    fun writeLiteral(bytes: ByteArray, suffix: String) {
        output.write(bytes)
        write(suffix)
    }

    fun write(command: String) {
        output.write((command + "\r\n").toByteArray(Charsets.US_ASCII))
        output.flush()
    }

    fun authenticate(channel: MailChannel, address: String, code: String): MailCheck {
        require(MailService.resolve(address) != null && validMailCode(code))
        return if (channel == MailChannel.IMAP) imap(address, code) else smtp(address, code)
    }

    private fun imap(address: String, code: String): MailCheck {
        val greeting = line()
        if (!greeting.startsWith("* OK ", true) || greeting.contains("LOGINDISABLED", true))
            return MailCheck.UNSUPPORTED
        val escaped = code.replace("\\", "\\\\").replace("\"", "\\\"")
        write("A1 LOGIN \"$address\" \"$escaped\"")
        repeat(32) {
            val reply = line()
            if (reply.startsWith("* ")) return@repeat
            return when {
                reply.startsWith("A1 OK ", true) -> MailCheck.OK
                reply.startsWith("A1 NO ", true) -> MailCheck.REJECTED
                else -> MailCheck.UNSUPPORTED
            }
        }
        return MailCheck.UNSUPPORTED
    }

    fun status(): InboxResult {
        write("A2 STATUS INBOX (MESSAGES UNSEEN UIDVALIDITY UIDNEXT)")
        val failed = InboxResult(MailCheck.UNSUPPORTED)
        var counts: InboxCount? = null
        repeat(32) {
            val response = line()
            when {
                response.startsWith("A2 OK ", true) -> return counts?.let { InboxResult(MailCheck.OK, it) } ?: failed
                response.startsWith("* STATUS ", true) -> {
                    if (counts != null) return failed
                    counts = parseStatus(response) ?: return failed
                }
                !response.startsWith("* ") -> return failed
            }
        }
        return failed
    }

    private fun parseStatus(response: String): InboxCount? {
        val fields = Regex("""\* STATUS (?:INBOX|"INBOX") \(([A-Z0-9 ]+)\)""")
            .matchEntire(response.uppercase())?.groupValues?.get(1)?.split(' ') ?: return null
        if (fields.size != 8) return null
        val values = fields.chunked(2).associate { (key, value) ->
            key to (value.toLongOrNull()?.takeIf { it in 0..4294967295L } ?: return null)
        }
        val total = values["MESSAGES"] ?: return null
        val unread = values["UNSEEN"] ?: return null
        val validity = values["UIDVALIDITY"] ?: return null
        val next = values["UIDNEXT"] ?: return null
        if (unread > total || validity == 0L || next == 0L) return null
        return InboxCount(total, unread, validity, next)
    }

    private fun smtp(address: String, code: String): MailCheck {
        var greeting = line()
        while (greeting.startsWith("220-")) greeting = line()
        if (!greeting.startsWith("220 ")) return MailCheck.UNSUPPORTED
        write("EHLO [127.0.0.1]")
        var login = false
        var reply: String
        do {
            reply = line()
            if (!reply.startsWith("250-") && !reply.startsWith("250 ")) return MailCheck.UNSUPPORTED
            val features = reply.drop(4).uppercase().replaceFirst("AUTH=", "AUTH ").split(' ')
            if (features.first() == "AUTH" && "LOGIN" in features) login = true
        } while (reply.startsWith("250-"))
        if (!login) return MailCheck.UNSUPPORTED
        write("AUTH LOGIN")
        for (field in listOf(address, code)) {
            val challenge = line()
            if (challenge.startsWith("535 ")) return MailCheck.REJECTED
            if (!challenge.startsWith("334 ")) return MailCheck.UNSUPPORTED
            write(Base64.getEncoder().encodeToString(field.toByteArray()))
        }
        return when (line().take(4)) {
            "235 " -> MailCheck.OK
            "535 " -> MailCheck.REJECTED
            else -> MailCheck.UNSUPPORTED
        }
    }
}
