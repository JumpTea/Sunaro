// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.connectors.oauth

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * RFC 7636 Proof Key for Code Exchange (PKCE) and OAuth CSRF state primitives.
 *
 * Only the S256 challenge method is produced or accepted. `plain` is intentionally
 * absent: RFC 9700 requires public clients to use S256 and forbids downgrade to plain.
 * The verifier is a high-entropy random value (32 random bytes = 256 bits = 43
 * base64url characters by default, configurable up to 128 characters).
 */
object OAuthPkce {
    const val MIN_VERIFIER_LENGTH = 43
    const val MAX_VERIFIER_LENGTH = 128
    const val CHALLENGE_METHOD = "S256"
    const val DEFAULT_VERIFIER_BYTES = 32
    const val DEFAULT_STATE_BYTES = 32

    private val verifierPattern = Regex("^[A-Za-z0-9\\-._~]{43,128}$")
    private val statePattern = Regex("^[A-Za-z0-9_-]{43,128}$")

    /** A PKCE pair. [toString] never prints the secret verifier. */
    data class PkcePair(val verifier: String, val challenge: String) {
        val method: String get() = CHALLENGE_METHOD

        override fun toString(): String =
            "PkcePair(verifier=<redacted>, challenge=$challenge, method=$CHALLENGE_METHOD)"
    }

    /**
     * Generates a code_verifier from [byteLength] cryptographically random bytes.
     * Base64url without padding maps 32..96 bytes to 43..128 allowed characters.
     */
    fun generateVerifier(
        random: SecureRandom = SecureRandom(),
        byteLength: Int = DEFAULT_VERIFIER_BYTES,
    ): String {
        require(byteLength in 32..96) { "PKCE verifier entropy must be 32..96 bytes" }
        val bytes = ByteArray(byteLength)
        random.nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    /** Validates the RFC 7636 §4.1 syntax: 43..128 chars from [A-Z] [a-z] [0-9] "-" "." "_" "~". */
    fun isValidVerifier(verifier: String): Boolean = verifierPattern.matches(verifier)

    /**
     * BASE64URL-ENCODE(SHA256(ASCII(code_verifier))) without padding, as required by
     * RFC 7636 §4.2 for the S256 code_challenge_method.
     */
    fun challengeS256(verifier: String): String {
        require(isValidVerifier(verifier)) { "Invalid PKCE code_verifier" }
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(verifier.toByteArray(Charsets.US_ASCII))
        return Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
    }

    /** Generates a fresh verifier and its S256 challenge. */
    fun generatePkce(
        random: SecureRandom = SecureRandom(),
        byteLength: Int = DEFAULT_VERIFIER_BYTES,
    ): PkcePair {
        val verifier = generateVerifier(random, byteLength)
        return PkcePair(verifier = verifier, challenge = challengeS256(verifier))
    }

    /** Generates an unguessable CSRF `state` value (at least 128 bits of entropy). */
    fun generateState(
        random: SecureRandom = SecureRandom(),
        byteLength: Int = DEFAULT_STATE_BYTES,
    ): String {
        require(byteLength in 16..96) { "OAuth state entropy must be 16..96 bytes" }
        val bytes = ByteArray(byteLength)
        random.nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    /** Matches the shape of states produced by [generateState] for the supported entropy range. */
    fun isPlausibleState(state: String): Boolean = statePattern.matches(state)

    /** Compares two values without leaking content or length through early byte exits. */
    fun constantTimeEquals(a: String, b: String): Boolean {
        val digest = MessageDigest.getInstance("SHA-256")
        val left = digest.digest(a.toByteArray(Charsets.UTF_8))
        val right = digest.digest(b.toByteArray(Charsets.UTF_8))
        return MessageDigest.isEqual(left, right)
    }
}

/**
 * A pending authorization transaction. It exists only in memory so a process restart
 * can never resume a stale code exchange, and its verifier is redacted from logs.
 */
data class PendingOAuthAuthorization(
    val state: String,
    val connectorId: String,
    val redirectUri: String,
    val codeVerifier: String,
    val codeChallenge: String,
    val scopes: List<String>,
    val createdAtMillis: Long,
    val expiresAtMillis: Long,
) {
    override fun toString(): String =
        "PendingOAuthAuthorization(connectorId=$connectorId, redirectUri=$redirectUri, " +
            "scopes=$scopes, expiresAtMillis=$expiresAtMillis)"
}

/**
 * In-memory, single-use OAuth state registry.
 *
 * Every authorization callback consumes its state exactly once. A replayed callback,
 * an expired transaction, a state superseded by a newer authorization for the same
 * connector, or an unknown state is rejected. Capacity is bounded so abandoned logins
 * cannot grow memory without limit.
 */
class OAuthStateStore(private val maxPending: Int = 32) {
    sealed interface ConsumeResult {
        data class Accepted(val authorization: PendingOAuthAuthorization) : ConsumeResult
        data class Expired(val connectorId: String, val expiresAtMillis: Long) : ConsumeResult
        data object Unknown : ConsumeResult
    }

    private val lock = Any()
    private val pending = LinkedHashMap<String, PendingOAuthAuthorization>()

    init {
        require(maxPending in 1..1024) { "maxPending must be 1..1024" }
    }

    /**
     * Creates a PKCE pair and a one-time state for [connectorId]. A new authorization
     * invalidates any earlier pending authorization for the same connector so only
     * the most recently launched browser flow can complete.
     */
    fun issue(
        connectorId: String,
        redirectUri: String,
        scopes: List<String>,
        now: Long,
        ttlMillis: Long,
        random: SecureRandom = SecureRandom(),
    ): PendingOAuthAuthorization {
        require(connectorId.isNotBlank()) { "connectorId must not be blank" }
        require(redirectUri.isNotBlank()) { "redirectUri must not be blank" }
        require(scopes.isNotEmpty()) { "At least one scope is required" }
        require(ttlMillis > 0) { "ttlMillis must be positive" }
        synchronized(lock) {
            removeWhere { now >= it.expiresAtMillis }
            removeWhere { it.connectorId == connectorId }
            while (pending.size >= maxPending) {
                val oldest = pending.values.minByOrNull { it.createdAtMillis } ?: break
                pending.remove(oldest.state)
            }
            var state: String
            var pair: OAuthPkce.PkcePair
            do {
                state = OAuthPkce.generateState(random)
                pair = OAuthPkce.generatePkce(random)
            } while (pending.containsKey(state))
            val expiresAt = if (Long.MAX_VALUE - now < ttlMillis) Long.MAX_VALUE else now + ttlMillis
            val item = PendingOAuthAuthorization(
                state = state,
                connectorId = connectorId,
                redirectUri = redirectUri,
                codeVerifier = pair.verifier,
                codeChallenge = pair.challenge,
                scopes = scopes.toList(),
                createdAtMillis = now,
                expiresAtMillis = expiresAt,
            )
            pending[state] = item
            return item
        }
    }

    /**
     * Atomically removes and returns the pending transaction for [state].
     * The entry is gone even when it has expired, so neither outcome can replay.
     */
    fun consume(state: String, now: Long): ConsumeResult = synchronized(lock) {
        val item = pending.remove(state) ?: return ConsumeResult.Unknown
        if (now >= item.expiresAtMillis) {
            ConsumeResult.Expired(item.connectorId, item.expiresAtMillis)
        } else {
            ConsumeResult.Accepted(item)
        }
    }

    /** Returns the active pending transaction for a connector, purging expired entries. */
    fun pendingFor(connectorId: String, now: Long): PendingOAuthAuthorization? = synchronized(lock) {
        removeWhere { now >= it.expiresAtMillis }
        pending.values.firstOrNull { it.connectorId == connectorId }
    }

    /** Invalidates every pending authorization for [connectorId]; returns how many were removed. */
    fun discardConnector(connectorId: String): Int = synchronized(lock) {
        val before = pending.size
        removeWhere { it.connectorId == connectorId }
        before - pending.size
    }

    fun clear() = synchronized(lock) { pending.clear() }

    fun size(now: Long): Int = synchronized(lock) {
        removeWhere { now >= it.expiresAtMillis }
        pending.size
    }

    private inline fun removeWhere(predicate: (PendingOAuthAuthorization) -> Boolean) {
        val iterator = pending.values.iterator()
        while (iterator.hasNext()) {
            if (predicate(iterator.next())) iterator.remove()
        }
    }
}
