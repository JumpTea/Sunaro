// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.connectors.remote

import java.io.InputStream
import java.net.URI
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.Locale
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** Fixed protocol limits. Keeping them in one place makes the security envelope easy to audit. */
object RemotePcProtocol {
    const val REQUEST_DOMAIN = "sunaro-remote-pc-v1"
    const val APPROVAL_DOMAIN = "sunaro-remote-pc-approval-v1"
    const val ACTION_PATH = "/v1/remote-pc/actions"

    /** Requests more than 60 seconds away from the receiver clock are rejected. */
    const val SIGNATURE_WINDOW_MS = 60_000L

    const val DEFAULT_PAIRING_TTL_MS = 120_000L
    const val MAX_PAIRING_TTL_MS = 600_000L
    const val MAX_PAIRING_ATTEMPTS = 5

    const val DEFAULT_APPROVAL_TTL_MS = 60_000L
    const val MAX_APPROVAL_TTL_MS = 300_000L
    const val MAX_PENDING_APPROVALS = 1_024

    const val MAX_SNIPPET_BYTES = 8 * 1024
    const val MAX_WRITE_CONTENT_BYTES = 64 * 1024
    const val MAX_CLIPBOARD_BYTES = 16 * 1024
    const val MAX_NONCE_CACHE = 8_192

    const val DEFAULT_OUTPUT_LIMIT_BYTES = 64 * 1024
    const val MAX_OUTPUT_LIMIT_BYTES = 512 * 1024
}

enum class RemoteCapability { READ_ONLY, APPROVAL_REQUIRED }

/**
 * The complete, closed set of remote actions. An action is either harmless metadata/snippet reading
 * or it requires a live, explicit, host-bound user approval token.
 */
enum class RemoteAction(val wireName: String, val capability: RemoteCapability) {
    STATUS("status", RemoteCapability.READ_ONLY),
    LIST_DIRECTORY("list_dir", RemoteCapability.READ_ONLY),
    READ_FILE_SNIPPET("read_file_snippet", RemoteCapability.READ_ONLY),

    OPEN_APP("open_app", RemoteCapability.APPROVAL_REQUIRED),
    RUN_RESTRICTED_COMMAND("run_command", RemoteCapability.APPROVAL_REQUIRED),
    WRITE_FILE("write_file", RemoteCapability.APPROVAL_REQUIRED),
    WRITE_CLIPBOARD("write_clipboard", RemoteCapability.APPROVAL_REQUIRED),
    READ_CLIPBOARD("read_clipboard", RemoteCapability.APPROVAL_REQUIRED);

    companion object {
        fun fromWire(value: String): RemoteAction? = entries.firstOrNull { it.wireName == value }
    }
}

enum class RemotePcError {
    // Transport / pairing setup
    INSECURE_ENDPOINT,
    INVALID_HOST,
    INVALID_FINGERPRINT,
    PAIRING_UNAVAILABLE,
    PAIRING_EXPIRED,
    INVALID_PAIRING_CODE,
    PAIRING_ATTEMPTS_EXCEEDED,

    // Link state
    NOT_PAIRED,
    PAIRING_REVOKED,
    LINK_DISCONNECTED,
    LINK_OFFLINE,
    HOST_MISMATCH,
    SESSION_MISMATCH,

    // Request / policy
    INVALID_REQUEST,
    INVALID_ACTION,
    INVALID_ARGUMENT,
    NOT_APPROVAL_REQUIRED,
    CONFIRMATION_REQUIRED,
    APPROVAL_REQUIRED,
    APPROVAL_INVALID,
    APPROVAL_HOST_MISMATCH,
    APPROVAL_ACTION_MISMATCH,
    APPROVAL_EXPIRED,
    APPROVAL_ALREADY_USED,
    APPROVAL_LIMIT_REACHED,

    // Signature verification
    TIMESTAMP_OUTSIDE_WINDOW,
    INVALID_SIGNATURE,
    REPLAYED_NONCE,
    NONCE_CACHE_FULL
}

class RemotePcException(val error: RemotePcError, message: String = error.name) : Exception(message)

/** Host identity as advertised by the PC during pairing. Endpoints must be HTTPS. */
data class RemotePcHost(
    val hostId: String,
    val hostFingerprint: String,
    val displayName: String,
    val endpoint: String
)

/** Returned by [RemotePcBridge.beginPairing]. The code is one-time and short lived. */
data class RemotePcPairingInvite(
    val code: String,
    val host: RemotePcHost,
    val issuedAt: Long,
    val expiresAt: Long,
    val maxAttempts: Int
) {
    override fun toString(): String =
        "RemotePcPairingInvite(code=<redacted>, host=$host, issuedAt=$issuedAt, expiresAt=$expiresAt, maxAttempts=$maxAttempts)"
}

/** Public view of a paired session. The session secret is never exposed. */
data class RemotePcPairingSummary(
    val sessionId: String,
    val host: RemotePcHost,
    val deviceFingerprint: String,
    val pairedAt: Long
)

/** A policy-checked remote action with its arguments. Arguments never enter the audit log. */
data class RemoteActionRequest(
    val action: RemoteAction,
    val arguments: Map<String, String> = emptyMap()
) {
    fun canonicalBody(): String = RemotePcCrypto.canonicalBody(action, arguments)
}

/** Signed wire request. Every field except [signature] is covered by HMAC-SHA256. */
data class RemoteSignedRequest(
    val method: String,
    val path: String,
    val sessionId: String,
    val hostId: String,
    val deviceFingerprint: String,
    val timestamp: Long,
    val nonce: String,
    val body: String,
    val approvalId: String? = null,
    val signature: String = ""
) {
    fun headers(): Map<String, String> {
        val result = LinkedHashMap<String, String>()
        result["X-Sunaro-Signature-Version"] = RemotePcProtocol.REQUEST_DOMAIN
        result["X-Sunaro-Session"] = sessionId
        result["X-Sunaro-Host"] = hostId
        result["X-Sunaro-Device"] = deviceFingerprint
        result["X-Sunaro-Timestamp"] = timestamp.toString()
        result["X-Sunaro-Nonce"] = nonce
        if (approvalId != null) result["X-Sunaro-Approval"] = approvalId
        result["X-Sunaro-Signature"] = signature
        return result
    }
}

/**
 * Explicit user approval for one concrete action against one concrete host. It is short lived,
 * single-use, and signed with the paired session secret. The raw secret is never part of the token.
 */
data class RemoteApprovalToken(
    val tokenId: String,
    val sessionId: String,
    val hostId: String,
    val hostFingerprint: String,
    val deviceFingerprint: String,
    val actionDigest: String,
    val issuedAt: Long,
    val expiresAt: Long,
    val signature: String = ""
) {
    override fun toString(): String =
        "RemoteApprovalToken(tokenId=$tokenId, sessionId=$sessionId, hostId=$hostId, " +
            "actionDigest=$actionDigest, issuedAt=$issuedAt, expiresAt=$expiresAt, signature=<redacted>)"
}

enum class RemotePcState { UNPAIRED, CONNECTED, DISCONNECTED, OFFLINE, REVOKED }

enum class RemoteAuditKind { PAIRING, APPROVAL, DISPATCH, REQUEST_SIGN, REQUEST_VERIFY, LINK_STATE, REVOCATION }

enum class RemoteAuditOutcome { ALLOWED, DENIED, STATE_CHANGED }

/**
 * Redacted audit record. It deliberately contains no arguments, file contents, clipboard text,
 * pairing codes, signatures, tokens, or secrets.
 */
data class RemoteAuditRecord(
    val sequence: Long,
    val timestamp: Long,
    val kind: RemoteAuditKind,
    val outcome: RemoteAuditOutcome,
    val action: RemoteAction?,
    val capability: RemoteCapability?,
    val hostId: String?,
    val reason: String
)

data class RemotePcOutput(
    val text: String,
    val truncated: Boolean,
    val returnedBytes: Int
)

/** Authorized action plus the exact signed request the transport should send to the PC. */
data class RemoteActionTicket(
    val request: RemoteActionRequest,
    val capability: RemoteCapability,
    val signedRequest: RemoteSignedRequest,
    val approvalTokenId: String?,
    val host: RemotePcHost,
    val issuedAt: Long
)

/** Cryptographic and canonicalization helpers. Pure JVM so unit tests run fully offline. */
object RemotePcCrypto {
    private val HEX = "0123456789abcdef".toCharArray()

    fun sha256Hex(value: String): String = sha256Hex(value.toByteArray(Charsets.UTF_8))

    fun sha256Hex(value: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(value)
        val out = CharArray(digest.size * 2)
        for (i in digest.indices) {
            val b = digest[i].toInt() and 0xFF
            out[i * 2] = HEX[b ushr 4]
            out[i * 2 + 1] = HEX[b and 0x0F]
        }
        return String(out)
    }

    /** Android device / PC public-key fingerprint helper (lowercase SHA-256 hex). */
    fun fingerprintOf(publicKey: ByteArray): String = sha256Hex(publicKey)

    fun hmacSha256Base64Url(secret: ByteArray, message: String): String {
        if (secret.isEmpty()) {
            throw RemotePcException(RemotePcError.INVALID_ARGUMENT, "HMAC secret must not be empty")
        }
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(secret, "HmacSHA256"))
        return Base64.getUrlEncoder().withoutPadding().encodeToString(mac.doFinal(message.toByteArray(Charsets.UTF_8)))
    }

    fun constantTimeEquals(a: String, b: String): Boolean =
        MessageDigest.isEqual(a.toByteArray(Charsets.UTF_8), b.toByteArray(Charsets.UTF_8))

    fun canonicalBody(action: RemoteAction, arguments: Map<String, String>): String = buildString {
        append("action=").append(action.wireName).append('\n')
        for ((key, value) in arguments.toSortedMap()) {
            append(key.length).append(':').append(key)
            append('=').append(value.length).append(':').append(value).append('\n')
        }
    }

    fun actionDigest(action: RemoteAction, arguments: Map<String, String>): String =
        sha256Hex(canonicalBody(action, arguments))

    fun requestCanonicalString(request: RemoteSignedRequest): String = listOf(
        RemotePcProtocol.REQUEST_DOMAIN,
        request.method,
        request.path,
        request.sessionId,
        request.hostId,
        request.deviceFingerprint,
        request.timestamp.toString(),
        request.nonce,
        request.approvalId ?: "-",
        sha256Hex(request.body)
    ).joinToString("\n")

    fun approvalCanonicalString(token: RemoteApprovalToken): String = listOf(
        RemotePcProtocol.APPROVAL_DOMAIN,
        token.tokenId,
        token.sessionId,
        token.hostId,
        token.hostFingerprint,
        token.deviceFingerprint,
        token.actionDigest,
        token.issuedAt.toString(),
        token.expiresAt.toString()
    ).joinToString("\n")

    fun newNonce(random: SecureRandom = SecureRandom()): String {
        val bytes = ByteArray(16)
        random.nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    internal fun normalizePairingCode(value: String): String =
        value.filter { !it.isWhitespace() && it != '-' }.uppercase(Locale.ROOT)

    internal fun normalizeHostId(value: String): String {
        val trimmed = value.trim().lowercase(Locale.ROOT)
        if (!trimmed.matches(Regex("[a-z0-9][a-z0-9._-]{0,63}"))) {
            throw RemotePcException(RemotePcError.INVALID_HOST, "invalid remote PC host id")
        }
        return trimmed
    }

    internal fun normalizeFingerprint(value: String): String {
        val trimmed = value.trim().lowercase(Locale.ROOT)
        if (!trimmed.matches(Regex("[0-9a-f]{32,128}"))) {
            throw RemotePcException(RemotePcError.INVALID_FINGERPRINT, "invalid device fingerprint")
        }
        return trimmed
    }

    internal fun normalizeHost(host: RemotePcHost): RemotePcHost {
        val id = normalizeHostId(host.hostId)
        val fingerprint = normalizeFingerprint(host.hostFingerprint)
        val name = host.displayName.trim()
        if (name.isEmpty() || name.length > 80 || name.any { it.code < 0x20 || it.code == 0x7F }) {
            throw RemotePcException(RemotePcError.INVALID_HOST, "invalid remote PC display name")
        }
        val endpoint = normalizeSecureEndpoint(host.endpoint)
        return host.copy(hostId = id, hostFingerprint = fingerprint, displayName = name, endpoint = endpoint)
    }

    /** Only HTTPS endpoints are allowed; plaintext HTTP (even on loopback or LAN) is rejected. */
    internal fun normalizeSecureEndpoint(value: String): String {
        val raw = value.trim()
        if (raw.isEmpty() || raw.length > 512 || raw.any { it.code <= 0x20 || it.code == 0x7F }) {
            throw RemotePcException(RemotePcError.INSECURE_ENDPOINT, "invalid remote PC endpoint")
        }
        val uri = try {
            URI(raw)
        } catch (_: Exception) {
            throw RemotePcException(RemotePcError.INSECURE_ENDPOINT, "invalid remote PC endpoint")
        }
        if (!"https".equals(uri.scheme, ignoreCase = true)) {
            throw RemotePcException(RemotePcError.INSECURE_ENDPOINT, "remote PC endpoint must use HTTPS")
        }
        if (uri.isOpaque || uri.host.isNullOrBlank() || uri.userInfo != null || uri.fragment != null) {
            throw RemotePcException(RemotePcError.INSECURE_ENDPOINT, "remote PC endpoint must be a plain HTTPS URL")
        }
        val rawAuthority = uri.rawAuthority
        if (rawAuthority.isNullOrBlank() || rawAuthority.contains('@')) {
            throw RemotePcException(RemotePcError.INSECURE_ENDPOINT, "remote PC endpoint authority rejected")
        }
        val port = uri.port
        if (port < -1 || port == 0 || port > 65535) {
            throw RemotePcException(RemotePcError.INSECURE_ENDPOINT, "remote PC endpoint port rejected")
        }
        return raw
    }
}

/**
 * Strict per-action argument and capability policy. Unknown keys, traversal paths, oversized
 * payloads and unrestricted shell syntax are rejected before anything is approved or signed.
 */
object RemotePcPolicy {
    private val APP_ID = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,127}")
    private val RESTRICTED_CHARS = Regex("[A-Za-z0-9 ._:/=-]{1,512}")

    /** Deliberately tiny allowlist of read-only diagnostic executables. No shells, no mutation. */
    private val RESTRICTED_COMMANDS = setOf(
        "ls", "dir", "pwd", "whoami", "date", "time", "echo", "hostname",
        "ipconfig", "ifconfig", "systeminfo", "tasklist", "df", "free", "uptime", "ver"
    )

    private fun invalid(): Nothing =
        throw RemotePcException(RemotePcError.INVALID_ARGUMENT, "remote PC action argument rejected")

    private fun requireKeys(
        arguments: Map<String, String>,
        required: Set<String>,
        optional: Set<String> = emptySet()
    ) {
        val allowed = required + optional
        if (!allowed.containsAll(arguments.keys) || !arguments.keys.containsAll(required)) invalid()
    }

    private fun validatePath(path: String) {
        if (path.isEmpty() || path.length > 1_024) invalid()
        if (path.any { it.code < 0x20 || it.code == 0x7F }) invalid()
        val segments = path.split('/', '\\')
        // Windows strips trailing spaces/dots from path components, so a segment made only of
        // dots/spaces (e.g. ".. ", ".. .") can resolve to "." or "..". Reject all such segments.
        if (segments.any { segment ->
                segment.isNotEmpty() && segment.all { it == '.' || it == ' ' }
            }
        ) invalid()
    }

    private fun utf8LengthCapped(text: CharSequence, cap: Int): Int {
        var bytes = 0
        var index = 0
        while (index < text.length) {
            val codePoint = Character.codePointAt(text, index)
            val length = when {
                codePoint <= 0x7F -> 1
                codePoint <= 0x7FF -> 2
                codePoint in 0xD800..0xDFFF -> 1
                codePoint <= 0xFFFF -> 3
                else -> 4
            }
            bytes += length
            if (bytes > cap) return bytes
            index += Character.charCount(codePoint)
        }
        return bytes
    }

    fun validate(request: RemoteActionRequest) {
        val arguments = request.arguments
        when (request.action) {
            RemoteAction.STATUS, RemoteAction.READ_CLIPBOARD -> {
                requireKeys(arguments, emptySet())
            }

            RemoteAction.LIST_DIRECTORY -> {
                requireKeys(arguments, setOf("path"), setOf("limit"))
                validatePath(arguments.getValue("path"))
                arguments["limit"]?.let { raw ->
                    val limit = raw.toIntOrNull() ?: invalid()
                    if (limit !in 1..500) invalid()
                }
            }

            RemoteAction.READ_FILE_SNIPPET -> {
                requireKeys(arguments, setOf("path"), setOf("offset", "maxBytes"))
                validatePath(arguments.getValue("path"))
                arguments["offset"]?.let { raw ->
                    val offset = raw.toLongOrNull() ?: invalid()
                    if (offset < 0 || offset > (1L shl 40)) invalid()
                }
                arguments["maxBytes"]?.let { raw ->
                    val maxBytes = raw.toIntOrNull() ?: invalid()
                    if (maxBytes !in 1..RemotePcProtocol.MAX_SNIPPET_BYTES) invalid()
                }
            }

            RemoteAction.OPEN_APP -> {
                requireKeys(arguments, setOf("app"))
                if (!APP_ID.matches(arguments.getValue("app"))) invalid()
            }

            RemoteAction.RUN_RESTRICTED_COMMAND -> {
                requireKeys(arguments, setOf("command"))
                val command = arguments.getValue("command").trim()
                if (command.length > 512 || !RESTRICTED_CHARS.matches(command)) invalid()
                val executable = command.substringBefore(' ').lowercase(Locale.ROOT)
                if (executable !in RESTRICTED_COMMANDS) invalid()
            }

            RemoteAction.WRITE_FILE -> {
                requireKeys(arguments, setOf("path", "content"), setOf("append"))
                validatePath(arguments.getValue("path"))
                val content = arguments.getValue("content")
                if (content.length > RemotePcProtocol.MAX_WRITE_CONTENT_BYTES ||
                    utf8LengthCapped(content, RemotePcProtocol.MAX_WRITE_CONTENT_BYTES) > RemotePcProtocol.MAX_WRITE_CONTENT_BYTES
                ) invalid()
                arguments["append"]?.let { if (it != "true" && it != "false") invalid() }
            }

            RemoteAction.WRITE_CLIPBOARD -> {
                requireKeys(arguments, setOf("text"))
                val text = arguments.getValue("text")
                if (text.length > RemotePcProtocol.MAX_CLIPBOARD_BYTES ||
                    utf8LengthCapped(text, RemotePcProtocol.MAX_CLIPBOARD_BYTES) > RemotePcProtocol.MAX_CLIPBOARD_BYTES
                ) invalid()
            }
        }
    }
}

/** Bounded output helpers. They never buffer more than the configured ceiling. */
object RemotePcOutputs {
    private fun requireLimit(maxBytes: Int) {
        require(maxBytes in 1..RemotePcProtocol.MAX_OUTPUT_LIMIT_BYTES) {
            "maxBytes must be in 1..${RemotePcProtocol.MAX_OUTPUT_LIMIT_BYTES}"
        }
    }

    private fun utf8Length(codePoint: Int): Int = when {
        codePoint <= 0x7F -> 1
        codePoint <= 0x7FF -> 2
        codePoint in 0xD800..0xDFFF -> 1
        codePoint <= 0xFFFF -> 3
        else -> 4
    }

    /** Truncates on a code-point boundary without copying or scanning the entire huge input. */
    fun truncate(text: CharSequence, maxBytes: Int = RemotePcProtocol.DEFAULT_OUTPUT_LIMIT_BYTES): RemotePcOutput {
        requireLimit(maxBytes)
        val builder = StringBuilder(minOf(text.length, maxBytes))
        var bytes = 0
        var index = 0
        var truncated = false
        while (index < text.length) {
            val codePoint = Character.codePointAt(text, index)
            val size = utf8Length(codePoint)
            if (bytes + size > maxBytes) {
                truncated = true
                break
            }
            builder.appendCodePoint(codePoint)
            bytes += size
            index += Character.charCount(codePoint)
        }
        return RemotePcOutput(builder.toString(), truncated, bytes)
    }

    /** Reads at most maxBytes + 1 bytes from the stream, so a hostile/huge response cannot OOM. */
    fun readBounded(input: InputStream, maxBytes: Int = RemotePcProtocol.DEFAULT_OUTPUT_LIMIT_BYTES): RemotePcOutput {
        requireLimit(maxBytes)
        val buffer = ByteArray(maxBytes + 1)
        var read = 0
        while (read < buffer.size) {
            val count = input.read(buffer, read, buffer.size - read)
            if (count < 0) break
            if (count == 0) {
                val single = input.read()
                if (single < 0) break
                buffer[read++] = single.toByte()
            } else {
                read += count
            }
        }
        val truncated = read > maxBytes
        val length = if (truncated) maxBytes else read
        val prefix = utf8PrefixLength(buffer, length)
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPLACE)
            .onUnmappableCharacter(CodingErrorAction.REPLACE)
        val text = decoder.decode(ByteBuffer.wrap(buffer, 0, prefix)).toString()
        return RemotePcOutput(text, truncated, prefix)
    }

    /** Drops an incomplete trailing UTF-8 sequence so truncation never emits a broken character. */
    private fun utf8PrefixLength(bytes: ByteArray, length: Int): Int {
        if (length <= 0) return 0
        var index = length - 1
        var continuation = 0
        while (index >= 0 && continuation < 3 && (bytes[index].toInt() and 0xC0) == 0x80) {
            index--
            continuation++
        }
        if (index < 0) return length
        val lead = bytes[index].toInt() and 0xFF
        val expected = when (lead) {
            in 0xC0..0xDF -> 2
            in 0xE0..0xEF -> 3
            in 0xF0..0xF7 -> 4
            else -> 1
        }
        return if (length - index < expected) index else length
    }
}
