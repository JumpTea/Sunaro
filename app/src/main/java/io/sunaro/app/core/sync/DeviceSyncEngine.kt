// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.sync

import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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
import java.io.IOException
import java.util.Base64
import java.util.UUID
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * End-to-end encrypted incremental sync for cross-device task/session continuity.
 *
 * Privacy red line: only the four structured, non-secret collections in [SyncKind] may enter the
 * outbox, and [SyncPrivacyFilter] is applied to both local writes and decrypted remote records.
 * Plaintext email bodies, private keys, authorization codes and unredacted private files are
 * rejected before encryption or merge. The sync server only sees opaque encrypted envelopes.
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
