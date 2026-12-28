// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.sync

import io.sunaro.app.core.privacy.OutboundPrivacyGateway
import io.sunaro.app.core.privacy.SensitiveKind
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.Locale
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * End-to-end encrypted incremental sync for cross-device task/session continuity.
 *
 * Privacy red line: only the four structured, non-secret collections in [SyncKind] may enter the
 * outbox, and [SyncPrivacyFilter] is applied to both local writes and decrypted remote records.
 * Plaintext email bodies, private keys, authorization codes and unredacted private files are
 * rejected before encryption or merge. The sync server only sees opaque encrypted envelopes.
 */

open class SyncException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

class SyncCryptoException(message: String, cause: Throwable? = null) : SyncException(message, cause)

class SyncProtocolException(message: String, cause: Throwable? = null) : SyncException(message, cause)

class SyncTransportException(message: String, cause: Throwable? = null) : SyncException(message, cause)

class SyncPayloadRejectedException(val findings: List<PrivacyFinding>) : SyncException(
    "Sync payload rejected: " + findings.joinToString(", ") { "${it.violation} at ${it.path}" }
)

@Serializable
enum class SyncKind {
    /** Task board cards and their durable progress state. */
    TASK_BOARD,

    /** Follow-up / waiting-on state for conversations and commitments. */
    FOLLOW_UP,

    /** Connector metadata such as provider, host and capabilities (never credentials). */
    CONNECTOR_META,

    /** Short briefing digest intended for display on another device. */
    BRIEF_DIGEST
}

@Serializable
data class SyncAttachment(
    val id: String,
    val name: String = "",
    val mediaType: String = "",
    val redacted: Boolean = false,
    val digest: String = ""
)

/**
 * Structured sync payload. Free-form content belongs in [summary] (brief, already-summarized
 * text) and [metadata] (small non-secret key/value pairs). Email bodies, credentials and raw
 * files are rejected by [SyncPrivacyFilter].
 */
@Serializable
data class SyncPayload(
    val title: String = "",
    val summary: String = "",
    val status: String = "",
    val metadata: Map<String, String> = emptyMap(),
    val attachments: List<SyncAttachment> = emptyList()
)

@Serializable
data class SyncRecord(
    val recordId: String,
    val kind: SyncKind,
    val payload: SyncPayload? = null,
    val deleted: Boolean = false,
    val lamport: Long,
    val updatedAt: Long,
    val deviceId: String
) {
    init {
        require(recordId.isNotBlank() && deviceId.isNotBlank()) { "Record and device ids are required" }
        require(lamport >= 0 && updatedAt >= 0) { "Record version must be non-negative" }
        require(deleted == (payload == null)) { "Tombstones carry no payload; live records carry one" }
    }
}

/** Opaque envelope stored by a self-hosted sync server. Only routing metadata is visible. */
@Serializable
data class SyncEnvelope(
    val envelopeId: String,
    val deviceId: String,
    val recordId: String,
    val iv: String,
    val ciphertext: String
)

/** AES-GCM-256 sealed bytes. [iv] is always 12 fresh random bytes. */
class SealedPayload(val iv: ByteArray, val ciphertext: ByteArray) {
    override fun toString(): String = "SealedPayload(iv=${iv.size}B, ciphertext=${ciphertext.size}B)"
}

/**
 * AES-GCM-256 authenticated encryption with a random 96-bit IV and AAD binding the writer
 * deviceId and recordId. A ciphertext cannot be replayed under another record or device id.
 */
class SyncCipher(key: ByteArray) {
    private val keySpec: SecretKeySpec
    private val random = SecureRandom()

    init {
        require(key.size == KEY_BYTES) { "AES-256 requires a 32-byte key" }
        keySpec = SecretKeySpec(key.copyOf(), "AES")
    }

    fun seal(deviceId: String, recordId: String, plaintext: ByteArray): SealedPayload {
        requireAadPart("deviceId", deviceId)
        requireAadPart("recordId", recordId)
        val iv = ByteArray(IV_BYTES).also(random::nextBytes)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, keySpec, GCMParameterSpec(TAG_BITS, iv))
        cipher.updateAAD(aad(deviceId, recordId))
        val ciphertext = cipher.doFinal(plaintext)
        return SealedPayload(iv, ciphertext)
    }

    fun open(deviceId: String, recordId: String, iv: ByteArray, ciphertext: ByteArray): ByteArray {
        try {
            requireAadPart("deviceId", deviceId)
            requireAadPart("recordId", recordId)
            if (iv.size != IV_BYTES) throw SyncCryptoException("Invalid sync IV length")
            if (ciphertext.size < TAG_BITS / 8) throw SyncCryptoException("Encrypted sync payload is truncated")
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, keySpec, GCMParameterSpec(TAG_BITS, iv))
            cipher.updateAAD(aad(deviceId, recordId))
            return cipher.doFinal(ciphertext)
        } catch (e: SyncCryptoException) {
            throw e
        } catch (e: GeneralSecurityException) {
            throw SyncCryptoException("Sync record authentication failed", e)
        } catch (e: IllegalArgumentException) {
            throw SyncCryptoException("Invalid sync cipher parameters", e)
        }
    }

    private fun requireAadPart(name: String, value: String) {
        require(value.isNotBlank() && value.length <= 256 && '\u0000' !in value) { "Invalid $name for sync AAD" }
    }

    /**
     * Length-prefixed AAD so `("ab","c")` and `("a","bc")` never collide. It binds the protocol
     * version, writer deviceId and recordId into the GCM tag.
     */
    private fun aad(deviceId: String, recordId: String): ByteArray {
        val domain = AAD_DOMAIN.toByteArray(Charsets.UTF_8)
        // WTF-8 keeps valid strings byte-identical to UTF-8 while preserving unpaired
        // surrogates, so distinct ids can never collapse to the same AAD bytes.
        val device = encodeWtf8(deviceId)
        val record = encodeWtf8(recordId)
        val buffer = ByteBuffer.allocate(4 + domain.size + 4 + device.size + 4 + record.size)
        buffer.putInt(domain.size).put(domain)
        buffer.putInt(device.size).put(device)
        buffer.putInt(record.size).put(record)
        return buffer.array()
    }

    companion object {
        const val KEY_BYTES = 32
        const val IV_BYTES = 12
        const val TAG_BITS = 128
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val AAD_DOMAIN = "sunaro.sync.record.v1"

        fun generateKey(): ByteArray = ByteArray(KEY_BYTES).also { SecureRandom().nextBytes(it) }
    }
}

enum class PrivacyViolation {
    EMAIL_BODY,
    CREDENTIAL_OR_PRIVATE_KEY,
    UNREDACTED_PRIVATE_FILE,
    FORBIDDEN_FIELD,
    LIMIT_EXCEEDED
}

data class PrivacyFinding(val violation: PrivacyViolation, val path: String, val reason: String)

/**
 * Default-deny payload inspector. It rejects plaintext email bodies/raw MIME, private keys,
 * passwords/authorization codes/tokens, unredacted private files and filesystem paths before a
 * payload can be written locally or accepted from a remote device.
 */
object SyncPrivacyFilter {
    const val MAX_TITLE = 300
    const val MAX_SUMMARY = 8_000
    const val MAX_STATUS = 200
    const val MAX_METADATA_FIELDS = 64
    const val MAX_METADATA_KEY = 64
    const val MAX_METADATA_VALUE = 2_000
    const val MAX_ATTACHMENTS = 32
    const val MAX_ATTACHMENT_NAME = 200

    private val EMAIL_BODY_KEYS = setOf(
        "body", "rawbody", "emailbody", "mailbody", "messagebody", "fullbody", "htmlbody", "textbody",
        "emailtext", "mailtext", "fulltext", "rawmessage", "rawemail", "rawmail", "emailcontent",
        "mailcontent", "rawmime", "mime", "eml", "rfc822", "originalmessage", "emailsource",
        "mailsource", "rawsource", "outgoingbody", "incomingbody", "邮件全文", "邮件正文", "正文",
        "原文", "邮件内容", "原始邮件"
    )

    private val CREDENTIAL_KEYS = setOf(
        "password", "passwd", "pwd", "passcode", "passwordhash", "secret", "clientsecret", "sharedsecret",
        "apikey", "apisecret", "accesstoken", "refreshtoken", "idtoken", "token", "bearertoken",
        "authorization", "auth", "authcode", "authorizationcode", "credential", "credentials",
        "privatekey", "privatekeypem", "seedphrase", "mnemonic", "recoverycode", "otp", "pin",
        "emailpassword", "imappassword", "smtppassword", "apppassword", "appspecificpassword",
        "cookie", "sessioncookie", "sessionid", "签名密钥", "私钥", "授权码", "密码", "口令", "密钥",
        "令牌", "验证码", "动态码", "安全码"
    )

    private val CREDENTIAL_SUFFIXES = setOf(
        "password", "passwd", "passcode", "secret", "token", "apikey", "privatekey", "authcode",
        "authorizationcode", "credential", "credentials"
    )

    private val FILE_KEYS = setOf(
        "filebytes", "rawfile", "rawbytes", "filecontent", "filedata", "fileblob", "attachmentdata",
        "attachmentbytes", "attachmentcontent", "attachments", "localpath", "filepath", "fullpath",
        "absolutepath", "fileuri", "privatefile", "unredactedfile", "base64", "base64data", "dataurl",
        "rawattachment", "附件", "附件内容", "文件内容", "文件路径", "原文件", "私有文件"
    )

    private val FORBIDDEN_KEYS = setOf("content", "rawcontent", "rawdata", "blob")

    private val EMAIL_HEADER_LINE = Regex(
        """(?im)^\s*(from|to|cc|bcc|subject|date|message-id|mime-version|content-type|""" +
            """content-transfer-encoding|reply-to|in-reply-to|references|received|return-path|""" +
            """dkim-signature)\s*:"""
    )
    private val pemBegin = "-".repeat(5) + "BEGIN "
    private val pemEnd = "-".repeat(5)
    private val MIME_MARKER = Regex("(?i)(?:content-transfer-encoding\\s*:|\\bmime-version\\s*:\\s*1\\.0\\b|${pemBegin}(?:mime|pgp) )")
    private val HTML_BODY = Regex("""(?is)<html[\s>].*<body[\s>]""")
    private val PRIVATE_KEY_PATTERN = Regex("(?i)${pemBegin}[A-Z0-9 ]*PRIVATE KEY(?: BLOCK)?${pemEnd}")

    private val SECRET_PATTERNS = listOf(
        Regex("""\bAKIA[0-9A-Z]{16}\b"""),
        Regex("""\bASIA[0-9A-Z]{16}\b"""),
        Regex("""\bsk-(?:proj-|ant-)?[A-Za-z0-9_-]{16,}\b"""),
        Regex("""\bgh[pousr]_[A-Za-z0-9]{20,}\b"""),
        Regex("""\bxox[baprs]-[A-Za-z0-9-]{10,}\b"""),
        Regex("""\bAIza[0-9A-Za-z_-]{30,}\b"""),
        Regex("""\beyJ[A-Za-z0-9_-]{8,}\.eyJ[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}\b"""),
        Regex("""(?i)\bBearer\s+[A-Za-z0-9._~+/=-]{12,}"""),
        Regex("""(?i)\bBasic\s+[A-Za-z0-9+/]{12,}={0,2}\b"""),
        Regex(
            """(?i)\b(?:password|passwd|pwd|passcode|secret|client[_-]?secret|api[_-]?key|apikey|""" +
                """access[_-]?token|refresh[_-]?token|auth[_-]?code|authorization[_-]?code|""" +
                """verification[_-]?code|otp|pin)\b\s*(?:[:=]|是|为)\s*["']?[^\s"',;，。；]{3,}"""
        ),
        Regex("""(?:授权码|密码|口令|密钥|私钥|令牌|验证码|安全码|动态码)\s*(?:是|为|[:：=])\s*[^\s，。；;,]{3,}""")
    )

    // Paths are private even when preceded by a key/value separator such as `=`, `:`, `,`
    // or markup punctuation, so only an alphanumeric predecessor disqualifies a boundary.
    private val FILE_URI = Regex("""(?i)(?:^|[^a-z0-9])(?:file|content)://""")
    private val DATA_URI = Regex("""(?i)data:[a-z0-9.+-]+/[a-z0-9.+-]+;base64,""")
    private val PRIVATE_ABSOLUTE_PATH = Regex(
        "(?i)(?:^|[^a-z0-9])(?:[a-z]:\\\\|" +
            listOf("users", "home", "storage", "sdcard", "private", "var/mobile").joinToString("|") { "/$it/" } +
            "|~/)"
    )
    private val PATH_TRAVERSAL = Regex("""(?:^|[^A-Za-z0-9])\.\.[\\/]""")
    private val BASE64_BLOB = Regex("""^[A-Za-z0-9+/]{200,}={0,2}$""")

    /** Inspect a payload without mutating anything. An empty list means the payload is safe to sync. */
    fun inspect(payload: SyncPayload): List<PrivacyFinding> {
        val findings = ArrayList<PrivacyFinding>()
        fun add(violation: PrivacyViolation, path: String, reason: String) {
            if (findings.none { it.violation == violation && it.path == path }) {
                findings += PrivacyFinding(violation, path, reason)
            }
        }

        fun inspectText(path: String, value: String, maxLength: Int) {
            if (value.length > maxLength) add(PrivacyViolation.LIMIT_EXCEEDED, path, "value exceeds $maxLength characters")
            if (looksLikeEmailBody(value)) {
                add(PrivacyViolation.EMAIL_BODY, path, "value contains a plaintext email body or raw MIME headers")
            }
            if (containsCredential(value)) {
                add(PrivacyViolation.CREDENTIAL_OR_PRIVATE_KEY, path, "value contains a private key, authorization code or secret")
            }
            if (looksLikePrivateFileReference(value)) {
                add(PrivacyViolation.UNREDACTED_PRIVATE_FILE, path, "value references an unredacted private file")
            }
            val gatewayFindings = OutboundPrivacyGateway.inspect(value)
            if (gatewayFindings.any { it != SensitiveKind.LOCAL_PATH && it != SensitiveKind.CONTROL_CHARS }) {
                add(PrivacyViolation.CREDENTIAL_OR_PRIVATE_KEY, path, "value contains sensitive data flagged by OutboundPrivacyGateway")
            }
            if (SensitiveKind.LOCAL_PATH in gatewayFindings) {
                add(PrivacyViolation.UNREDACTED_PRIVATE_FILE, path, "value contains a local absolute path")
            }
            if (value.any { it.code in 0x202A..0x202E || it.code in 0x2066..0x2069 || it == '\u200E' || it == '\u200F' || it == '\u061C' }) {
                add(PrivacyViolation.CREDENTIAL_OR_PRIVATE_KEY, path, "value contains hidden bidi control characters")
            }
        }

        inspectText("payload.title", payload.title, MAX_TITLE)
        inspectText("payload.summary", payload.summary, MAX_SUMMARY)
        inspectText("payload.status", payload.status, MAX_STATUS)

        if (payload.metadata.size > MAX_METADATA_FIELDS) {
            add(PrivacyViolation.LIMIT_EXCEEDED, "payload.metadata", "too many metadata fields")
        }
        for ((key, value) in payload.metadata) {
            val path = "payload.metadata[$key]"
            val normalized = normalizeKey(key)
            if (key.isBlank() || key.length > MAX_METADATA_KEY) {
                add(PrivacyViolation.LIMIT_EXCEEDED, path, "metadata key is invalid or too long")
            }
            when {
                normalized in EMAIL_BODY_KEYS ->
                    add(PrivacyViolation.EMAIL_BODY, path, "field name denotes plaintext email content")
                normalized in CREDENTIAL_KEYS || CREDENTIAL_SUFFIXES.any { normalized.endsWith(it) } ->
                    add(PrivacyViolation.CREDENTIAL_OR_PRIVATE_KEY, path, "field name denotes a credential or private key")
                normalized in FILE_KEYS ->
                    add(PrivacyViolation.UNREDACTED_PRIVATE_FILE, path, "field name denotes an unredacted file or path")
                normalized in FORBIDDEN_KEYS ->
                    add(PrivacyViolation.FORBIDDEN_FIELD, path, "field name is not allowed in a sync payload")
            }
            inspectText("$path.value", value, MAX_METADATA_VALUE)
        }

        if (payload.attachments.size > MAX_ATTACHMENTS) {
            add(PrivacyViolation.LIMIT_EXCEEDED, "payload.attachments", "too many attachments")
        }
        payload.attachments.forEachIndexed { index, attachment ->
            val path = "payload.attachments[$index]"
            if (!attachment.redacted) {
                add(PrivacyViolation.UNREDACTED_PRIVATE_FILE, path, "attachments must be explicitly redacted before syncing")
            }
            if (attachment.id.isBlank() || attachment.id.length > 200 || '\u0000' in attachment.id) {
                add(PrivacyViolation.FORBIDDEN_FIELD, "$path.id", "attachment id is invalid")
            }
            if (attachment.name.length > MAX_ATTACHMENT_NAME || attachment.mediaType.length > 120) {
                add(PrivacyViolation.LIMIT_EXCEEDED, path, "attachment metadata is too long")
            }
            if (attachment.name.any { it == '/' || it == '\\' || it == '\u0000' } || ".." in attachment.name) {
                add(PrivacyViolation.UNREDACTED_PRIVATE_FILE, "$path.name", "attachment name must not expose a path")
            }
            if (attachment.digest.length > 128 || attachment.digest.any { it.isWhitespace() }) {
                add(PrivacyViolation.LIMIT_EXCEEDED, "$path.digest", "attachment digest is invalid")
            }
            inspectText("$path.name", attachment.name, MAX_ATTACHMENT_NAME)
        }
        return findings
    }

    fun requireClean(payload: SyncPayload) {
        val findings = inspect(payload)
        if (findings.isNotEmpty()) throw SyncPayloadRejectedException(findings)
    }

    private fun normalizeKey(key: String): String = buildString(key.length) {
        for (ch in key.lowercase(Locale.ROOT)) {
            if (ch.isLetterOrDigit()) append(ch)
        }
    }

    private fun looksLikeEmailBody(value: String): Boolean {
        if (value.indexOf('\n') >= 0 || value.indexOf('\r') >= 0) {
            val headers = EMAIL_HEADER_LINE.findAll(value.take(4096)).take(2).count()
            if (headers >= 2) return true
        }
        return MIME_MARKER.containsMatchIn(value) || HTML_BODY.containsMatchIn(value)
    }

    private fun containsCredential(value: String): Boolean =
        PRIVATE_KEY_PATTERN.containsMatchIn(value) || SECRET_PATTERNS.any { it.containsMatchIn(value) }

    private fun looksLikePrivateFileReference(value: String): Boolean {
        val trimmed = value.trim()
        return FILE_URI.containsMatchIn(value) ||
            DATA_URI.containsMatchIn(value) ||
            PRIVATE_ABSOLUTE_PATH.containsMatchIn(value) ||
            PATH_TRAVERSAL.containsMatchIn(value) ||
            (trimmed.length >= 200 && BASE64_BLOB.matches(trimmed))
    }
}

/**
 * Lamport logical clock. Local writes tick it; observing remote records advances it to at least
 * the remote counter, so causally later edits always outrank what they have seen.
 */
class LamportClock(initial: Long = 0L) {
    private var counter: Long = initial

    init {
        require(initial >= 0) { "Lamport counter must be non-negative" }
    }

    @Synchronized
    fun tick(): Long {
        check(counter < Long.MAX_VALUE) { "Lamport clock overflow" }
        counter += 1
        return counter
    }

    @Synchronized
    fun observe(remote: Long) {
        require(remote >= 0) { "Remote Lamport value must be non-negative" }
        if (remote > counter) counter = remote
    }

    @Synchronized
    fun value(): Long = counter
}

@Serializable
data class SyncPushRequest(
    val schema: Int = 1,
    val senderDeviceId: String,
    val envelopes: List<SyncEnvelope>
)

@Serializable
data class SyncPushResponse(
    val acceptedEnvelopeIds: List<String> = emptyList(),
    val rejectedEnvelopeIds: List<String> = emptyList()
)

@Serializable
data class SyncPullRequest(
    val schema: Int = 1,
    val deviceId: String,
    val cursor: String? = null,
    val limit: Int = 200
)

@Serializable
data class SyncPullResponse(
    val envelopes: List<SyncEnvelope>,
    val nextCursor: String? = null,
    val hasMore: Boolean = false
)

/**
 * Pluggable self-hosted sync transport. Implementations only ever receive opaque encrypted
 * envelopes plus device/cursor metadata; they never receive decryption keys or plaintext.
 */
interface SyncTransport {
    suspend fun push(request: SyncPushRequest): SyncPushResponse
    suspend fun pull(request: SyncPullRequest): SyncPullResponse
}

/** Result of merging a batch of remote envelopes into the local store. */
data class ImportReport(val applied: Int, val ignored: Int)

data class SyncReport(
    val pushed: Int,
    val acknowledged: Int,
    val rejected: Int,
    val pulled: Int,
    val applied: Int,
    val ignored: Int,
    val cursor: String?,
    val pending: Int
)

/**
 * Cross-device encrypted incremental sync engine.
 *
 * Merge rule (commutative, associative and idempotent): records are ordered by
 * `(lamport, updatedAt, deviceId, contentFingerprint)` and the greater record wins. Lamport
 * order makes causally later edits win; wall time and device id break concurrent ties
 * deterministically; the content fingerprint makes even a same-version conflict converge.
 * Tombstones are ordinary records with [SyncRecord.deleted] set and no payload, so a deletion
 * outranks every older version and propagates through the same incremental channel.
 */
class DeviceSyncEngine(
    val deviceId: String,
    key: ByteArray,
    private val transport: SyncTransport,
    initialClock: Long = 0L,
    initialRecords: Collection<SyncRecord> = emptyList(),
    private val wallClock: () -> Long = { System.currentTimeMillis() }
) {
    private val cipher = SyncCipher(key)
    private val json = Json {
        encodeDefaults = true
        ignoreUnknownKeys = true
    }
    private val clock = LamportClock(initialClock)
    private val lock = Any()
    private val syncMutex = Mutex()
    private val records = LinkedHashMap<String, SyncRecord>()
    private val outbox = LinkedHashMap<String, SyncEnvelope>()
    private var cursor: String? = null

    init {
        validateLocalIdentifier("deviceId", deviceId, 128)
        for (record in initialRecords) {
            validateLocalIdentifier("recordId", record.recordId, 200)
            validateLocalIdentifier("deviceId", record.deviceId, 128)
            if (!record.deleted) SyncPrivacyFilter.requireClean(requireNotNull(record.payload))
            val existing = records[record.recordId]
            if (existing == null || compareSyncRecords(record, existing) > 0) {
                records[record.recordId] = record
            }
            clock.observe(record.lamport)
        }
    }

    val logicalClock: Long get() = clock.value()

    val pendingCount: Int get() = synchronized(lock) { outbox.size }

    val lastCursor: String? get() = synchronized(lock) { cursor }

    fun record(recordId: String): SyncRecord? = synchronized(lock) { records[recordId] }

    fun records(): List<SyncRecord> = synchronized(lock) { records.values.toList() }

    fun pendingEnvelopes(): List<SyncEnvelope> = synchronized(lock) { outbox.values.toList() }

    /**
     * Create or update a local record. Privacy is enforced before the Lamport clock ticks, so a
     * rejected payload leaves the engine, outbox and transport completely untouched.
     */
    fun upsert(
        kind: SyncKind,
        recordId: String,
        payload: SyncPayload,
        updatedAt: Long = wallClock()
    ): SyncRecord {
        validateLocalIdentifier("recordId", recordId, 200)
        require(updatedAt >= 0) { "updatedAt must be non-negative" }
        SyncPrivacyFilter.requireClean(payload)
        return synchronized(lock) {
            val lamport = clock.tick()
            val record = SyncRecord(
                recordId = recordId,
                kind = kind,
                payload = payload,
                deleted = false,
                lamport = lamport,
                updatedAt = updatedAt,
                deviceId = deviceId
            )
            val envelope = sealRecord(record)
            records[recordId] = record
            outbox[envelope.envelopeId] = envelope
            record
        }
    }

    /** Write a tombstone. It carries no payload and wins over every lower-ordered version. */
    fun delete(recordId: String, kind: SyncKind? = null, updatedAt: Long = wallClock()): SyncRecord {
        validateLocalIdentifier("recordId", recordId, 200)
        require(updatedAt >= 0) { "updatedAt must be non-negative" }
        return synchronized(lock) {
            val existing = records[recordId]
            val resolvedKind = kind ?: existing?.kind
                ?: throw IllegalArgumentException("Unknown sync record: $recordId")
            val lamport = clock.tick()
            val record = SyncRecord(
                recordId = recordId,
                kind = resolvedKind,
                payload = null,
                deleted = true,
                lamport = lamport,
                updatedAt = updatedAt,
                deviceId = deviceId
            )
            val envelope = sealRecord(record)
            records[recordId] = record
            outbox[envelope.envelopeId] = envelope
            record
        }
    }

    /**
     * Decrypt, authenticate and privacy-check every envelope before merging anything. A single
     * invalid envelope rejects the whole batch atomically: no state, clock or cursor advances.
     */
    fun importEnvelopes(envelopes: List<SyncEnvelope>): ImportReport {
        if (envelopes.isEmpty()) return ImportReport(0, 0)
        val incoming = envelopes.map(::openEnvelope)
        return synchronized(lock) {
            var applied = 0
            var ignored = 0
            for (record in incoming) {
                clock.observe(record.lamport)
                val existing = records[record.recordId]
                if (existing == null || compareSyncRecords(record, existing) > 0) {
                    records[record.recordId] = record
                    applied++
                } else {
                    ignored++
                }
            }
            ImportReport(applied, ignored)
        }
    }

    /**
     * Incremental round trip: push only unacknowledged local envelopes, then pull every page
     * after the saved server cursor. Accepted outbox entries are removed only after the server
     * acknowledges them; pulled pages are merged atomically and the cursor advances after merge.
     */
    suspend fun sync(): SyncReport = syncMutex.withLock {
        val outgoing = synchronized(lock) { outbox.values.toList() }
        var acknowledged = 0
        var rejected = 0
        if (outgoing.isNotEmpty()) {
            val response = transport.push(SyncPushRequest(senderDeviceId = deviceId, envelopes = outgoing))
            val outgoingIds = outgoing.mapTo(HashSet()) { it.envelopeId }
            val acceptedIds = response.acceptedEnvelopeIds.filterTo(HashSet()) { it in outgoingIds }
            // A malformed server response may list the same envelope as both accepted and
            // rejected. Acknowledgement wins so the report never double-counts one envelope.
            val rejectedIds = response.rejectedEnvelopeIds
                .filterTo(HashSet()) { it in outgoingIds && it !in acceptedIds }
            rejected = rejectedIds.size
            synchronized(lock) {
                for (id in acceptedIds) {
                    if (outbox.remove(id) != null) acknowledged++
                }
            }
        }

        var pulled = 0
        var applied = 0
        var ignored = 0
        var pages = 0
        while (true) {
            pages++
            if (pages > MAX_PULL_PAGES) throw SyncTransportException("Sync pull exceeded the page limit")
            val beforeCursor = synchronized(lock) { cursor }
            val response = transport.pull(SyncPullRequest(deviceId = deviceId, cursor = beforeCursor))
            val next = response.nextCursor
            if (response.hasMore && (next == null || next == beforeCursor)) {
                throw SyncTransportException("Sync server did not advance its pull cursor")
            }
            if (response.envelopes.isNotEmpty()) {
                val merged = importEnvelopes(response.envelopes)
                pulled += response.envelopes.size
                applied += merged.applied
                ignored += merged.ignored
            }
            if (next != null) synchronized(lock) { cursor = next }
            if (!response.hasMore) break
        }
        SyncReport(
            pushed = outgoing.size,
            acknowledged = acknowledged,
            rejected = rejected,
            pulled = pulled,
            applied = applied,
            ignored = ignored,
            cursor = synchronized(lock) { cursor },
            pending = synchronized(lock) { outbox.size }
        )
    }

    private fun sealRecord(record: SyncRecord): SyncEnvelope {
        val plaintext = json.encodeToString(record).toByteArray(Charsets.UTF_8)
        val sealed = cipher.seal(record.deviceId, record.recordId, plaintext)
        return SyncEnvelope(
            envelopeId = UUID.randomUUID().toString(),
            deviceId = record.deviceId,
            recordId = record.recordId,
            iv = Base64.getEncoder().encodeToString(sealed.iv),
            ciphertext = Base64.getEncoder().encodeToString(sealed.ciphertext)
        )
    }

    private fun openEnvelope(envelope: SyncEnvelope): SyncRecord {
        validateEnvelope(envelope)
        val iv = decodeBase64("iv", envelope.iv)
        val ciphertext = decodeBase64("ciphertext", envelope.ciphertext)
        val plaintext = cipher.open(envelope.deviceId, envelope.recordId, iv, ciphertext)
        val record = try {
            json.decodeFromString<SyncRecord>(plaintext.toString(Charsets.UTF_8))
        } catch (e: Exception) {
            throw SyncProtocolException("Decrypted sync record is malformed", e)
        }
        if (record.recordId != envelope.recordId || record.deviceId != envelope.deviceId) {
            throw SyncProtocolException("Envelope metadata does not match the encrypted record")
        }
        if (record.lamport < 0 || record.updatedAt < 0) {
            throw SyncProtocolException("Sync record version is invalid")
        }
        if (!record.deleted) {
            val payload = record.payload ?: throw SyncProtocolException("Live sync record has no payload")
            SyncPrivacyFilter.requireClean(payload)
        }
        return record
    }

    private fun validateEnvelope(envelope: SyncEnvelope) {
        validateEnvelopeIdentifier("envelopeId", envelope.envelopeId, 256)
        validateEnvelopeIdentifier("deviceId", envelope.deviceId, 128)
        validateEnvelopeIdentifier("recordId", envelope.recordId, 200)
        if (envelope.iv.isEmpty() || envelope.ciphertext.isEmpty()) {
            throw SyncProtocolException("Encrypted sync envelope is incomplete")
        }
    }

    companion object {
        private const val MAX_PULL_PAGES = 10_000
    }
}

private fun validateLocalIdentifier(name: String, value: String, maxLength: Int) {
    require(value.isNotBlank()) { "$name is required" }
    require(value.length <= maxLength) { "$name is too long" }
    require('\u0000' !in value) { "$name contains an invalid character" }
}

private fun validateEnvelopeIdentifier(name: String, value: String, maxLength: Int) {
    if (value.isBlank() || value.length > maxLength || '\u0000' in value) {
        throw SyncProtocolException("Invalid $name in sync envelope")
    }
}

private fun decodeBase64(field: String, value: String): ByteArray = try {
    Base64.getDecoder().decode(value)
} catch (e: IllegalArgumentException) {
    throw SyncProtocolException("Invalid Base64 for $field in sync envelope", e)
}

private fun compareSyncRecords(a: SyncRecord, b: SyncRecord): Int {
    val byLamport = a.lamport.compareTo(b.lamport)
    if (byLamport != 0) return byLamport
    val byTime = a.updatedAt.compareTo(b.updatedAt)
    if (byTime != 0) return byTime
    val byDevice = a.deviceId.compareTo(b.deviceId)
    if (byDevice != 0) return byDevice
    return contentFingerprint(a).compareTo(contentFingerprint(b))
}

private fun contentFingerprint(record: SyncRecord): String {
    val digest = MessageDigest.getInstance("SHA-256")
    fun field(value: String?) {
        if (value == null) {
            digest.update(0)
            return
        }
        digest.update(1)
        // Lossless encoding: distinct UTF-16 strings (including lone surrogates) must produce
        // distinct fingerprints so merge tie-breaking stays commutative.
        val bytes = encodeWtf8(value)
        digest.update((bytes.size ushr 24).toByte())
        digest.update((bytes.size ushr 16).toByte())
        digest.update((bytes.size ushr 8).toByte())
        digest.update(bytes.size.toByte())
        digest.update(bytes)
    }
    field(if (record.deleted) "deleted" else "live")
    field(record.kind.name)
    val payload = record.payload
    if (payload != null) {
        field(payload.title)
        field(payload.summary)
        field(payload.status)
        field(payload.metadata.size.toString())
        payload.metadata.toSortedMap().forEach { (key, value) ->
            field(key)
            field(value)
        }
        field(payload.attachments.size.toString())
        payload.attachments.forEach { attachment ->
            field(attachment.id)
            field(attachment.name)
            field(attachment.mediaType)
            field(attachment.redacted.toString())
            field(attachment.digest)
        }
    }
    return hex(digest.digest())
}

/**
 * WTF-8 style lossless encoding: well-formed surrogate pairs use standard UTF-8 bytes
 * (existing hashes/AAD for valid strings stay byte-for-byte identical), while unpaired
 * surrogates are preserved as 3-byte sequences instead of collapsing to '?'.
 */
private fun encodeWtf8(value: String): ByteArray {
    val out = ByteArrayOutputStream(value.length * 3 + 4)
    var i = 0
    while (i < value.length) {
        val ch = value[i]
        val codePoint: Int
        if (ch.isHighSurrogate() && i + 1 < value.length && value[i + 1].isLowSurrogate()) {
            codePoint = 0x10000 + ((ch.code - 0xD800) shl 10) + (value[i + 1].code - 0xDC00)
            i += 2
        } else {
            codePoint = ch.code
            i += 1
        }
        when {
            codePoint < 0x80 -> out.write(codePoint)
            codePoint < 0x800 -> {
                out.write(0xC0 or (codePoint shr 6))
                out.write(0x80 or (codePoint and 0x3F))
            }
            codePoint < 0x10000 -> {
                out.write(0xE0 or (codePoint shr 12))
                out.write(0x80 or ((codePoint shr 6) and 0x3F))
                out.write(0x80 or (codePoint and 0x3F))
            }
            else -> {
                out.write(0xF0 or (codePoint shr 18))
                out.write(0x80 or ((codePoint shr 12) and 0x3F))
                out.write(0x80 or ((codePoint shr 6) and 0x3F))
                out.write(0x80 or (codePoint and 0x3F))
            }
        }
    }
    return out.toByteArray()
}

private fun hex(bytes: ByteArray): String {
    val chars = CharArray(bytes.size * 2)
    val digits = "0123456789abcdef"
    for (i in bytes.indices) {
        val value = bytes[i].toInt() and 0xff
        chars[i * 2] = digits[value ushr 4]
        chars[i * 2 + 1] = digits[value and 0x0f]
    }
    return String(chars)
}

/**
 * Production transport for a self-hosted sync server. Only HTTPS base URLs without embedded
 * credentials, queries or fragments are accepted; redirects are disabled so a request can never
 * be downgraded to cleartext. The server is expected to implement:
 *
 *  - `POST {base}/v1/sync/push` with a [SyncPushRequest] JSON body -> [SyncPushResponse]
 *  - `POST {base}/v1/sync/pull` with a [SyncPullRequest] JSON body -> [SyncPullResponse]
 */
class HttpsSelfHostedSyncTransport(
    baseUrl: String,
    client: OkHttpClient = OkHttpClient(),
    bearerToken: String? = null
) : SyncTransport {
    private val http: OkHttpClient = client.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .build()
    private val pushUrl: HttpUrl
    private val pullUrl: HttpUrl
    private val authorizationHeader: String?
    private val json = Json {
        encodeDefaults = true
        ignoreUnknownKeys = true
    }

    init {
        val parsed = baseUrl.trim().toHttpUrlOrNull()
            ?: throw IllegalArgumentException("Self-hosted sync base URL is invalid")
        require(parsed.isHttps) { "Self-hosted sync transport requires HTTPS" }
        require(parsed.username.isEmpty() && parsed.password.isEmpty()) {
            "Sync base URL must not embed credentials"
        }
        require(parsed.query == null && parsed.fragment == null) {
            "Sync base URL must not include a query or fragment"
        }
        val prefix = parsed.toString().trimEnd('/') + "/"
        pushUrl = (prefix + "v1/sync/push").toHttpUrl()
        pullUrl = (prefix + "v1/sync/pull").toHttpUrl()
        authorizationHeader = bearerToken?.trim()?.takeIf { it.isNotEmpty() }?.let { "Bearer $it" }
        require(authorizationHeader == null || authorizationHeader.all { it.code in 0x20..0x7e }) {
            "Invalid sync transport bearer token"
        }
    }

    override suspend fun push(request: SyncPushRequest): SyncPushResponse {
        val raw = postJson(pushUrl, json.encodeToString(request))
        return try {
            json.decodeFromString<SyncPushResponse>(raw)
        } catch (e: IllegalArgumentException) {
            throw SyncTransportException("Sync server returned an invalid push response", e)
        }
    }

    override suspend fun pull(request: SyncPullRequest): SyncPullResponse {
        val raw = postJson(pullUrl, json.encodeToString(request))
        return try {
            json.decodeFromString<SyncPullResponse>(raw)
        } catch (e: IllegalArgumentException) {
            throw SyncTransportException("Sync server returned an invalid pull response", e)
        }
    }

    private suspend fun postJson(url: HttpUrl, body: String): String {
        val builder = Request.Builder()
            .url(url)
            .post(body.toRequestBody(JSON_MEDIA_TYPE))
        authorizationHeader?.let { builder.header("Authorization", it) }
        val call = http.newCall(builder.build())
        val response = try {
            call.awaitResponse()
        } catch (e: IOException) {
            throw SyncTransportException("Sync transport failed", e)
        }
        return try {
            response.use { result ->
                if (!result.isSuccessful) {
                    throw SyncTransportException("Sync server returned HTTP ${result.code}")
                }
                result.body?.string() ?: throw SyncTransportException("Sync server returned an empty response")
            }
        } catch (e: IOException) {
            throw SyncTransportException("Sync response could not be read", e)
        }
    }

    private companion object {
        val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}

private suspend fun Call.awaitResponse(): Response = suspendCancellableCoroutine { continuation ->
    continuation.invokeOnCancellation { runCatching { cancel() } }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            if (continuation.isActive) continuation.resumeWithException(e)
        }

        override fun onResponse(call: Call, response: Response) {
            if (continuation.isActive) {
                continuation.resume(response)
            } else {
                runCatching { response.close() }
            }
        }
    })
}
