// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.connectors.oauth

import io.sunaro.app.core.store.CoreHttp
import io.sunaro.app.core.store.CoreJson
import io.sunaro.app.core.store.SecretStore
import io.sunaro.app.core.store.awaitResponse
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URI
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

/** Local configuration for one connector. A null/blank [clientId] keeps the connector in guided setup. */
data class OAuthClientConfig(
    val connectorId: String,
    val clientId: String? = null,
    val brokerConfigured: Boolean = false,
)

enum class CallbackRejectionReason {
    MALFORMED_CALLBACK,
    FRAGMENT_NOT_ALLOWED,
    MISSING_STATE,
    DUPLICATE_PARAMETER,
    INVALID_STATE,
    EXPIRED_STATE,
    UNSAFE_CALLBACK,
    REDIRECT_URI_MISMATCH,
    CONFLICTING_RESPONSE,
    INVALID_ERROR_CODE,
    MISSING_CODE,
    INVALID_CODE,
}

sealed class OAuthException(message: String, cause: Throwable? = null) : Exception(message, cause) {
    class ConfigurationRequired(val setup: ConnectorSetup) :
        OAuthException("Connector ${setup.connectorId} is not ready: ${setup.state}")

    class CallbackRejected(val reason: CallbackRejectionReason, val detail: String? = null) :
        OAuthException("OAuth callback rejected: $reason")

    class NotConnected(val connectorId: String) :
        OAuthException("Connector $connectorId is not connected")

    class ReauthenticationRequired(val connectorId: String, val reason: String) :
        OAuthException("Connector $connectorId requires reauthorization: $reason")

    class TokenExchangeFailed(
        val connectorId: String,
        val error: String?,
        val description: String?,
        cause: Throwable? = null,
    ) : OAuthException("Token exchange failed for $connectorId: ${error ?: "transport_error"}", cause)

    class RefreshFailed(
        val connectorId: String,
        val error: String?,
        val description: String?,
        cause: Throwable? = null,
    ) : OAuthException("Token refresh failed for $connectorId: ${error ?: "transport_error"}", cause)

    class StorageFailure(val connectorId: String, cause: Throwable? = null) :
        OAuthException("Could not persist OAuth session for $connectorId", cause)

    class StaleSession(val connectorId: String) :
        OAuthException("Connector $connectorId changed while the request was in flight")
}

/** Thrown by [OAuthTokenTransport] implementations for provider or network errors. */
class OAuthTransportException(
    val error: String?,
    val description: String? = null,
    val httpStatus: Int? = null,
    cause: Throwable? = null,
) : Exception(
    "OAuth transport error: ${error ?: "network_error"}" +
        (description?.let { " ($it)" } ?: ""),
    cause,
) {
    /** True when the authorization grant itself is no longer valid and the user must authorize again. */
    val requiresReauthentication: Boolean
        get() = error in REAUTHENTICATION_ERRORS

    private companion object {
        val REAUTHENTICATION_ERRORS = setOf(
            "invalid_grant",
            "invalid_token",
            "expired_token",
            "invalid_refresh_token",
            "token_expired",
            "token_revoked",
            "refresh_token_expired",
            "refresh_token_revoked",
        )
    }
}

data class OAuthTokenRequest(
    val connectorId: String,
    val clientId: String,
    val grantType: String,
    val tokenEndpoint: String,
    val code: String? = null,
    val codeVerifier: String? = null,
    val redirectUri: String? = null,
    val refreshToken: String? = null,
) {
    override fun toString(): String =
        "OAuthTokenRequest(connectorId=$connectorId, grantType=$grantType, tokenEndpoint=$tokenEndpoint)"
}

data class OAuthTokenResponse(
    val accessToken: String,
    val tokenType: String = "Bearer",
    val refreshToken: String? = null,
    val expiresInSeconds: Long? = null,
    val refreshTokenExpiresInSeconds: Long? = null,
    val scopes: Set<String>? = null,
) {
    override fun toString(): String =
        "OAuthTokenResponse(accessToken=<redacted>, refreshToken=${if (refreshToken == null) "null" else "<redacted>"}, " +
            "expiresInSeconds=$expiresInSeconds, scopes=$scopes)"
}

data class OAuthRevokeRequest(
    val connectorId: String,
    val clientId: String,
    val revocationEndpoint: String,
    val token: String,
    val tokenTypeHint: String?,
) {
    override fun toString(): String =
        "OAuthRevokeRequest(connectorId=$connectorId, tokenTypeHint=$tokenTypeHint, token=<redacted>)"
}

/**
 * Network boundary for OAuth token operations. The default implementation is
 * [OAuthHttpTokenTransport]; a service-side broker can provide its own transport
 * for connectors marked `requiresBroker`.
 */
interface OAuthTokenTransport {
    suspend fun exchange(request: OAuthTokenRequest): OAuthTokenResponse
    suspend fun refresh(request: OAuthTokenRequest): OAuthTokenResponse
    suspend fun revoke(request: OAuthRevokeRequest)
}

/** Persisted token grant. Never print it: [toString] redacts both tokens. */
@Serializable
data class OAuthTokenGrant(
    val accessToken: String,
    val tokenType: String = "Bearer",
    val refreshToken: String? = null,
    val expiresAtMillis: Long? = null,
    val refreshTokenExpiresAtMillis: Long? = null,
    val scopes: Set<String> = emptySet(),
) {
    override fun toString(): String =
        "OAuthTokenGrant(accessToken=<redacted>, refreshToken=${if (refreshToken == null) "null" else "<redacted>"}, " +
            "expiresAtMillis=$expiresAtMillis, refreshTokenExpiresAtMillis=$refreshTokenExpiresAtMillis, scopes=$scopes)"
}

/** Storage boundary for token grants. Production code should back this with [SecretStore]. */
interface OAuthTokenStore {
    fun load(connectorId: String): OAuthTokenGrant?
    fun save(connectorId: String, grant: OAuthTokenGrant)
    fun clear(connectorId: String)
}

/** Process-local store used by tests and as a safe default when no durable store is supplied. */
class InMemoryOAuthTokenStore : OAuthTokenStore {
    private val lock = Any()
    private val grants = HashMap<String, OAuthTokenGrant>()

    override fun load(connectorId: String): OAuthTokenGrant? = synchronized(lock) { grants[connectorId] }

    override fun save(connectorId: String, grant: OAuthTokenGrant) {
        synchronized(lock) { grants[connectorId] = grant }
    }

    override fun clear(connectorId: String) {
        synchronized(lock) { grants.remove(connectorId) }
    }

    fun contains(connectorId: String): Boolean = synchronized(lock) { connectorId in grants }
}

/** Encrypts grants through Sunaro's Android Keystore-backed [SecretStore]. */
class SecretStoreOAuthTokenStore(private val secrets: SecretStore) : OAuthTokenStore {
    override fun load(connectorId: String): OAuthTokenGrant? {
        val raw = secrets.get(slot(connectorId)) ?: return null
        return runCatching { CoreJson.decodeFromString(OAuthTokenGrant.serializer(), raw) }.getOrNull()
    }

    override fun save(connectorId: String, grant: OAuthTokenGrant) {
        val encoded = CoreJson.encodeToString(OAuthTokenGrant.serializer(), grant)
        if (!secrets.saveAccount(slot(connectorId), encoded)) {
            throw OAuthException.StorageFailure(connectorId)
        }
    }

    override fun clear(connectorId: String) {
        if (!secrets.removeAccount(slot(connectorId))) {
            throw OAuthException.StorageFailure(connectorId)
        }
    }

    private fun slot(connectorId: String) = "oauth.connector.$connectorId.v1"
}

/** Launchable authorization request. It contains the S256 challenge but never the verifier. */
data class OAuthAuthorizationRequest(
    val connectorId: String,
    val authorizationUrl: String,
    val state: String,
    val redirectUri: String,
    val scopes: List<String>,
    val expiresAtMillis: Long,
)

sealed interface OAuthStart {
    data class Ready(val request: OAuthAuthorizationRequest) : OAuthStart
    data class NeedsSetup(val setup: ConnectorSetup) : OAuthStart
}

sealed interface OAuthCallbackResult {
    data class Code(
        val connectorId: String,
        val code: String,
        val verifier: String,
        val redirectUri: String,
        val scopes: List<String>,
    ) : OAuthCallbackResult {
        override fun toString(): String =
            "OAuthCallbackResult.Code(connectorId=$connectorId, code=<redacted>, verifier=<redacted>, redirectUri=$redirectUri)"
    }

    data class Denied(
        val connectorId: String,
        val error: String,
        val description: String?,
    ) : OAuthCallbackResult
}

sealed interface OAuthCompletion {
    data class Connected(val session: OAuthSessionSnapshot) : OAuthCompletion
    data class Denied(val connectorId: String, val error: String, val description: String?) : OAuthCompletion
}

enum class OAuthSessionStatus { DISCONNECTED, AUTHORIZATION_PENDING, CONNECTED, REFRESHING, EXPIRED }

/** Token-free view of one connector's session. [connected] is true only for a live, unexpired grant. */
data class OAuthSessionSnapshot(
    val connectorId: String,
    val status: OAuthSessionStatus,
    val scopes: Set<String> = emptySet(),
    val expiresAtMillis: Long? = null,
    val refreshable: Boolean = false,
    val pendingAuthorizationExpiresAtMillis: Long? = null,
    val reason: String? = null,
) {
    val connected: Boolean get() = status == OAuthSessionStatus.CONNECTED
}

enum class RemoteRevocationOutcome { NOT_APPLICABLE, NO_SESSION, REVOKED, FAILED }

data class OAuthDisconnectResult(
    val connectorId: String,
    val status: OAuthSessionStatus,
    val localSessionCleared: Boolean,
    val pendingAuthorizationsCleared: Int,
    val remoteRevocation: RemoteRevocationOutcome,
)

/**
 * Standard OAuth 2.0 authorization-code + PKCE (S256) session manager.
 *
 * - Builds authorization URLs only for READY, S256-capable connectors.
 * - Validates callback URI, redirect URI, state (single-use, expiry-checked) and
 *   provider error responses before any token exchange.
 * - Tracks token expiry, refreshes with rotation, and discards in-flight results
 *   after a disconnect or a newer authorization.
 * - Disconnect clears every local trace first (runtime state, pending states,
 *   durable store) and then attempts remote revocation as a best-effort step.
 */
class OAuthSessionManager(
    private val transport: OAuthTokenTransport,
    private val configs: Map<String, OAuthClientConfig> = emptyMap(),
    private val store: OAuthTokenStore = InMemoryOAuthTokenStore(),
    private val clock: () -> Long = System::currentTimeMillis,
    private val random: SecureRandom = SecureRandom(),
    private val stateTtlMillis: Long = DEFAULT_STATE_TTL_MILLIS,
    private val refreshSkewMillis: Long = DEFAULT_REFRESH_SKEW_MILLIS,
    allowedCustomSchemes: Set<String> = setOf("sunaro"),
) {
    companion object {
        const val DEFAULT_STATE_TTL_MILLIS = 10 * 60_000L
        const val DEFAULT_REFRESH_SKEW_MILLIS = 60_000L
        private const val MAX_TOKEN_LIFETIME_SECONDS = 366L * 24 * 3600
        private const val MAX_REFRESH_LIFETIME_SECONDS = 10L * 366 * 24 * 3600
    }

    private val customSchemes: Set<String> = allowedCustomSchemes.map { it.lowercase() }.toSet()
    private val stateStore = OAuthStateStore()
    private val lock = Any()
    private val records = HashMap<String, SessionRecord>()
    private val refreshLocks = ConcurrentHashMap<String, Mutex>()

    init {
        require(stateTtlMillis > 0) { "stateTtlMillis must be positive" }
        require(refreshSkewMillis >= 0) { "refreshSkewMillis must not be negative" }
        require(customSchemes.all { schemePattern.matches(it) }) { "Invalid custom redirect scheme" }
    }

    private class SessionRecord {
        var grant: OAuthTokenGrant? = null
        var refreshing: Boolean = false
        var expiredReason: String? = null
        var generation: Long = 0L
    }

    private fun configFor(connectorId: String): OAuthClientConfig =
        configs[connectorId] ?: OAuthClientConfig(connectorId)

    /** Must be called while holding [lock]. */
    private fun record(connectorId: String): SessionRecord {
        records[connectorId]?.let { return it }
        val created = SessionRecord()
        created.grant = runCatching { store.load(connectorId) }.getOrNull()
        records[connectorId] = created
        return created
    }

    /** Metadata-driven setup state for [connectorId]; never claims a connection. */
    fun setup(connectorId: String): ConnectorSetup {
        val connector = ConnectorCatalog.require(connectorId)
        val config = configFor(connectorId)
        return ConnectorCatalog.setup(connector, config.clientId, config.brokerConfigured)
    }

    /**
     * Starts an authorization-code + PKCE flow. Read-only scopes are requested by
     * default; write scopes are added only for explicitly approved write action ids.
     */
    fun beginAuthorization(
        connectorId: String,
        redirectUri: String,
        approvedActionIds: Set<String> = emptySet(),
    ): OAuthStart {
        val connector = ConnectorCatalog.require(connectorId)
        val config = configFor(connectorId)
        val setup = ConnectorCatalog.setup(connector, config.clientId, config.brokerConfigured)
        if (setup.state != ConnectorSetupState.READY) return OAuthStart.NeedsSetup(setup)
        val clientId = config.clientId?.trim()
        if (!ConnectorCatalog.isUsableClientId(clientId)) return OAuthStart.NeedsSetup(setup)
        val validatedRedirect = validateRedirectUri(redirectUri)
        val scopes = connector.authorizationScopes(approvedActionIds)
        val now = clock()
        val pending = stateStore.issue(connectorId, validatedRedirect, scopes, now, stateTtlMillis, random)
        synchronized(lock) {
            val record = record(connectorId)
            record.generation++
            record.refreshing = false
        }
        val url = buildAuthorizationUrl(
            connector = connector,
            clientId = clientId!!,
            redirectUri = validatedRedirect,
            scopes = scopes,
            state = pending.state,
            challenge = pending.codeChallenge,
        )
        return OAuthStart.Ready(
            OAuthAuthorizationRequest(
                connectorId = connectorId,
                authorizationUrl = url,
                state = pending.state,
                redirectUri = validatedRedirect,
                scopes = scopes,
                expiresAtMillis = pending.expiresAtMillis,
            )
        )
    }

    /**
     * Strictly validates a callback URI and consumes its state exactly once.
     * Structural errors throw [OAuthException.CallbackRejected]; a provider error
     * response is returned as [OAuthCallbackResult.Denied] after state consumption.
     */
    fun handleCallback(callbackUri: String): OAuthCallbackResult {
        if (callbackUri.isEmpty() || callbackUri.length > MAX_CALLBACK_LENGTH ||
            callbackUri.any { it.isWhitespace() || it.code < 0x20 || it.code == 0x7F }
        ) {
            throw OAuthException.CallbackRejected(CallbackRejectionReason.MALFORMED_CALLBACK)
        }
        val uri = try {
            URI(callbackUri)
        } catch (_: Exception) {
            throw OAuthException.CallbackRejected(CallbackRejectionReason.MALFORMED_CALLBACK)
        }
        if (uri.rawFragment != null) {
            throw OAuthException.CallbackRejected(CallbackRejectionReason.FRAGMENT_NOT_ALLOWED)
        }
        if (uri.rawUserInfo != null) {
            throw OAuthException.CallbackRejected(CallbackRejectionReason.UNSAFE_CALLBACK)
        }
        val rawQuery = uri.rawQuery ?: throw OAuthException.CallbackRejected(CallbackRejectionReason.MISSING_STATE)
        val params = parseQuery(rawQuery)
            ?: throw OAuthException.CallbackRejected(CallbackRejectionReason.MALFORMED_CALLBACK)
        val states = params.filter { it.first == "state" }.map { it.second }
        if (states.isEmpty()) throw OAuthException.CallbackRejected(CallbackRejectionReason.MISSING_STATE)
        if (states.size > 1) {
            throw OAuthException.CallbackRejected(CallbackRejectionReason.DUPLICATE_PARAMETER, "state")
        }
        val state = states.single()
        if (!OAuthPkce.isPlausibleState(state)) {
            throw OAuthException.CallbackRejected(CallbackRejectionReason.INVALID_STATE)
        }
        // Consume before inspecting anything else: even a malformed or denied callback cannot replay.
        val pending = when (val consumed = stateStore.consume(state, clock())) {
            is OAuthStateStore.ConsumeResult.Accepted -> consumed.authorization
            is OAuthStateStore.ConsumeResult.Expired ->
                throw OAuthException.CallbackRejected(CallbackRejectionReason.EXPIRED_STATE)
            OAuthStateStore.ConsumeResult.Unknown ->
                throw OAuthException.CallbackRejected(CallbackRejectionReason.INVALID_STATE)
        }
        if (!sameRedirectBase(uri, pending.redirectUri)) {
            throw OAuthException.CallbackRejected(CallbackRejectionReason.REDIRECT_URI_MISMATCH)
        }

        val codes = params.filter { it.first == "code" }.map { it.second }
        val errors = params.filter { it.first == "error" }.map { it.second }
        val descriptions = params.filter { it.first == "error_description" }.map { it.second }
        if (codes.size > 1 || errors.size > 1 || descriptions.size > 1) {
            throw OAuthException.CallbackRejected(CallbackRejectionReason.DUPLICATE_PARAMETER)
        }
        if (codes.isNotEmpty() && errors.isNotEmpty()) {
            throw OAuthException.CallbackRejected(CallbackRejectionReason.CONFLICTING_RESPONSE)
        }
        if (errors.isNotEmpty()) {
            val error = errors.single()
            if (!errorCodePattern.matches(error)) {
                throw OAuthException.CallbackRejected(CallbackRejectionReason.INVALID_ERROR_CODE)
            }
            val description = descriptions.singleOrNull()?.let { sanitizeDescription(it) }
            return OAuthCallbackResult.Denied(pending.connectorId, error, description)
        }
        if (codes.isEmpty()) throw OAuthException.CallbackRejected(CallbackRejectionReason.MISSING_CODE)
        val code = codes.single()
        if (!isValidAuthorizationCode(code)) {
            throw OAuthException.CallbackRejected(CallbackRejectionReason.INVALID_CODE)
        }
        return OAuthCallbackResult.Code(
            connectorId = pending.connectorId,
            code = code,
            verifier = pending.codeVerifier,
            redirectUri = pending.redirectUri,
            scopes = pending.scopes,
        )
    }

    /** Handles the callback and, when authorized, exchanges the code for tokens. */
    suspend fun completeAuthorization(callbackUri: String): OAuthCompletion =
        when (val callback = handleCallback(callbackUri)) {
            is OAuthCallbackResult.Denied ->
                OAuthCompletion.Denied(callback.connectorId, callback.error, callback.description)
            is OAuthCallbackResult.Code -> OAuthCompletion.Connected(exchangeCode(callback))
        }

    /**
     * Exchanges a validated PKCE code for tokens and commits the session. If the
     * connector was disconnected or re-authorized while the request was in flight,
     * the response is discarded as [OAuthException.StaleSession].
     */
    suspend fun exchangeCode(callback: OAuthCallbackResult.Code): OAuthSessionSnapshot {
        val connectorId = callback.connectorId
        val connector = ConnectorCatalog.require(connectorId)
        if (!isValidAuthorizationCode(callback.code)) {
            throw OAuthException.CallbackRejected(CallbackRejectionReason.INVALID_CODE)
        }
        if (!OAuthPkce.isValidVerifier(callback.verifier)) {
            throw OAuthException.CallbackRejected(CallbackRejectionReason.MALFORMED_CALLBACK, "code_verifier")
        }
        val validatedRedirect = try {
            validateRedirectUri(callback.redirectUri)
        } catch (e: IllegalArgumentException) {
            throw OAuthException.CallbackRejected(CallbackRejectionReason.REDIRECT_URI_MISMATCH, e.message)
        }
        if (callback.scopes.isEmpty() || callback.scopes.any { !isValidScopeValue(it) }) {
            throw OAuthException.CallbackRejected(CallbackRejectionReason.MALFORMED_CALLBACK, "scopes")
        }
        val config = configFor(connectorId)
        val setup = ConnectorCatalog.setup(connector, config.clientId, config.brokerConfigured)
        if (setup.state != ConnectorSetupState.READY) throw OAuthException.ConfigurationRequired(setup)
        val clientId = config.clientId?.trim()
        if (!ConnectorCatalog.isUsableClientId(clientId)) throw OAuthException.ConfigurationRequired(setup)
        val generation = synchronized(lock) { record(connectorId).generation }
        val request = OAuthTokenRequest(
            connectorId = connectorId,
            clientId = clientId!!,
            grantType = "authorization_code",
            tokenEndpoint = connector.tokenEndpoint,
            code = callback.code,
            codeVerifier = callback.verifier,
            redirectUri = validatedRedirect,
        )
        val response = try {
            transport.exchange(request)
        } catch (e: CancellationException) {
            throw e
        } catch (e: OAuthTransportException) {
            throw OAuthException.TokenExchangeFailed(connectorId, e.error, e.description, e)
        } catch (e: Exception) {
            throw OAuthException.TokenExchangeFailed(connectorId, null, "transport_error", e)
        }
        val newGrant = try {
            grantFromResponse(response, callback.scopes.toSet(), clock(), null)
        } catch (e: OAuthTransportException) {
            throw OAuthException.TokenExchangeFailed(connectorId, e.error, e.description, e)
        }
        synchronized(lock) {
            val record = record(connectorId)
            if (record.generation != generation) throw OAuthException.StaleSession(connectorId)
            try {
                store.save(connectorId, newGrant)
            } catch (e: Exception) {
                throw OAuthException.StorageFailure(connectorId, e)
            }
            record.grant = newGrant
            record.refreshing = false
            record.expiredReason = null
            record.generation++
        }
        return snapshot(connectorId)
    }

    /** Token-free session snapshot for UI and diagnostics. */
    fun snapshot(connectorId: String, now: Long = clock()): OAuthSessionSnapshot {
        ConnectorCatalog.require(connectorId)
        val pending = stateStore.pendingFor(connectorId, now)
        return synchronized(lock) {
            val record = record(connectorId)
            val grant = record.grant
            val refreshable = grant != null && canRefresh(grant, now)
            val pendingExpiry = pending?.expiresAtMillis
            when {
                record.refreshing -> OAuthSessionSnapshot(
                    connectorId, OAuthSessionStatus.REFRESHING, grant?.scopes.orEmpty(),
                    grant?.expiresAtMillis, refreshable, pendingExpiry, null,
                )
                pending != null -> OAuthSessionSnapshot(
                    connectorId, OAuthSessionStatus.AUTHORIZATION_PENDING, grant?.scopes.orEmpty(),
                    grant?.expiresAtMillis, refreshable, pendingExpiry, null,
                )
                grant != null -> if (isExpired(grant, now)) {
                    OAuthSessionSnapshot(
                        connectorId, OAuthSessionStatus.EXPIRED, grant.scopes, grant.expiresAtMillis,
                        refreshable, null, record.expiredReason ?: "access_token_expired",
                    )
                } else {
                    OAuthSessionSnapshot(
                        connectorId, OAuthSessionStatus.CONNECTED, grant.scopes, grant.expiresAtMillis,
                        refreshable, null, null,
                    )
                }
                record.expiredReason != null -> OAuthSessionSnapshot(
                    connectorId, OAuthSessionStatus.EXPIRED, emptySet(), null, false, null,
                    record.expiredReason,
                )
                else -> OAuthSessionSnapshot(connectorId, OAuthSessionStatus.DISCONNECTED)
            }
        }
    }

    /**
     * Returns a usable access token, proactively refreshing inside the skew window
     * or after expiry. A transient refresh failure still returns the old token while
     * that token has not actually expired; an invalid grant requires reauthorization.
     */
    suspend fun accessToken(connectorId: String): String {
        ConnectorCatalog.require(connectorId)
        val current = synchronized(lock) { currentGrantOrThrow(connectorId, clock(), requireFresh = true) }
        if (current != null) return current.accessToken
        val mutex = refreshLocks.computeIfAbsent(connectorId) { Mutex() }
        return mutex.withLock {
            val now = clock()
            // Another coroutine may have refreshed while this one waited for the mutex.
            val recheck = synchronized(lock) { currentGrantOrThrow(connectorId, now, requireFresh = true) }
            if (recheck != null) return@withLock recheck.accessToken
            try {
                refreshLocked(connectorId, now)
            } catch (e: OAuthException.RefreshFailed) {
                val fallback = synchronized(lock) {
                    val grant = record(connectorId).grant
                    if (grant != null && grant.expiresAtMillis != null && clock() < grant.expiresAtMillis) {
                        grant.accessToken
                    } else {
                        null
                    }
                }
                if (fallback != null) return@withLock fallback
                throw e
            }
            synchronized(lock) {
                val grant = record(connectorId).grant
                if (grant == null) {
                    val reason = record(connectorId).expiredReason
                    if (reason != null) throw OAuthException.ReauthenticationRequired(connectorId, reason)
                    throw OAuthException.NotConnected(connectorId)
                }
                if (grant.expiresAtMillis != null && clock() >= grant.expiresAtMillis) {
                    throw OAuthException.ReauthenticationRequired(connectorId, "access_token_expired")
                }
                grant.accessToken
            }
        }
    }

    /**
     * Forces a refresh using the refresh token, serialized per connector. Rotation
     * replaces the stored refresh token, and a stale response after disconnect or a
     * newer login is never saved.
     */
    suspend fun refreshAccessToken(connectorId: String): OAuthSessionSnapshot {
        ConnectorCatalog.require(connectorId)
        val mutex = refreshLocks.computeIfAbsent(connectorId) { Mutex() }
        return mutex.withLock {
            refreshLocked(connectorId, clock())
            snapshot(connectorId)
        }
    }

    /** Returns the current grant when it does not need a refresh, or null when refresh is required. */
    private fun currentGrantOrThrow(connectorId: String, now: Long, requireFresh: Boolean): OAuthTokenGrant? {
        val record = record(connectorId)
        val grant = record.grant
        if (grant == null) {
            val reason = record.expiredReason
            if (reason != null) throw OAuthException.ReauthenticationRequired(connectorId, reason)
            throw OAuthException.NotConnected(connectorId)
        }
        return if (requireFresh && needsRefresh(grant, now)) null else grant
    }

    /** Must be called while holding the per-connector refresh mutex. */
    private suspend fun refreshLocked(connectorId: String, now: Long) {
        val preparation: RefreshPreparation = synchronized(lock) {
            val record = record(connectorId)
            val grant = record.grant
            if (grant == null) {
                val reason = record.expiredReason
                if (reason != null) throw OAuthException.ReauthenticationRequired(connectorId, reason)
                throw OAuthException.NotConnected(connectorId)
            }
            val refreshToken = grant.refreshToken
            if (refreshToken == null) {
                if (isExpired(grant, now)) {
                    dropGrantLocked(connectorId, record, "no_refresh_token")
                    throw OAuthException.ReauthenticationRequired(connectorId, "no_refresh_token")
                }
                return@synchronized RefreshPreparation.NotNeeded(grant)
            }
            if (grant.refreshTokenExpiresAtMillis != null && now >= grant.refreshTokenExpiresAtMillis) {
                dropGrantLocked(connectorId, record, "refresh_token_expired")
                throw OAuthException.ReauthenticationRequired(connectorId, "refresh_token_expired")
            }
            val connector = ConnectorCatalog.require(connectorId)
            val config = configFor(connectorId)
            val setup = ConnectorCatalog.setup(connector, config.clientId, config.brokerConfigured)
            if (setup.state != ConnectorSetupState.READY) throw OAuthException.ConfigurationRequired(setup)
            val clientId = config.clientId?.trim()
            if (!ConnectorCatalog.isUsableClientId(clientId)) throw OAuthException.ConfigurationRequired(setup)
            record.refreshing = true
            RefreshPreparation.Ready(
                grant = grant,
                refreshToken = refreshToken,
                clientId = clientId!!,
                generation = record.generation,
                tokenEndpoint = connector.effectiveRefreshEndpoint,
            )
        }
        if (preparation is RefreshPreparation.NotNeeded) return
        val ready = preparation as RefreshPreparation.Ready
        val request = OAuthTokenRequest(
            connectorId = connectorId,
            clientId = ready.clientId,
            grantType = "refresh_token",
            tokenEndpoint = ready.tokenEndpoint,
            refreshToken = ready.refreshToken,
        )
        val response = try {
            transport.refresh(request)
        } catch (e: CancellationException) {
            synchronized(lock) {
                val record = record(connectorId)
                if (record.generation == ready.generation) {
                    record.refreshing = false
                    if (isExpired(ready.grant, clock())) {
                        record.expiredReason = record.expiredReason ?: "access_token_expired"
                    }
                }
            }
            throw e
        } catch (e: OAuthTransportException) {
            if (e.requiresReauthentication) {
                val handled = synchronized(lock) {
                    val record = record(connectorId)
                    if (record.generation != ready.generation) {
                        false
                    } else {
                        dropGrantLocked(connectorId, record, e.error ?: "invalid_grant")
                        true
                    }
                }
                if (!handled) throw OAuthException.StaleSession(connectorId)
                throw OAuthException.ReauthenticationRequired(connectorId, e.error ?: "invalid_grant")
            }
            synchronized(lock) {
                val record = record(connectorId)
                if (record.generation == ready.generation) {
                    record.refreshing = false
                    if (isExpired(ready.grant, clock())) {
                        record.expiredReason = "access_token_expired"
                    }
                }
            }
            throw OAuthException.RefreshFailed(connectorId, e.error, e.description, e)
        } catch (e: Exception) {
            synchronized(lock) {
                val record = record(connectorId)
                if (record.generation == ready.generation) {
                    record.refreshing = false
                    if (isExpired(ready.grant, clock())) {
                        record.expiredReason = "access_token_expired"
                    }
                }
            }
            throw OAuthException.RefreshFailed(connectorId, null, "transport_error", e)
        }
        val newGrant = try {
            grantFromResponse(response, ready.grant.scopes, clock(), ready.grant)
        } catch (e: OAuthTransportException) {
            synchronized(lock) {
                val record = record(connectorId)
                if (record.generation == ready.generation) {
                    record.refreshing = false
                    if (isExpired(ready.grant, clock())) {
                        record.expiredReason = "access_token_expired"
                    }
                }
            }
            throw OAuthException.RefreshFailed(connectorId, e.error, e.description, e)
        }
        synchronized(lock) {
            val record = record(connectorId)
            if (record.generation != ready.generation) throw OAuthException.StaleSession(connectorId)
            try {
                store.save(connectorId, newGrant)
            } catch (e: Exception) {
                record.refreshing = false
                if (isExpired(ready.grant, clock())) record.expiredReason = "access_token_expired"
                throw OAuthException.StorageFailure(connectorId, e)
            }
            record.grant = newGrant
            record.refreshing = false
            record.expiredReason = null
            record.generation++
        }
    }

    /**
     * Disconnects a connector. Local cleanup happens first and unconditionally:
     * pending states and runtime session are discarded and the durable grant is
     * removed before any best-effort remote revocation is attempted. An in-flight
     * refresh or exchange can no longer commit its response afterwards.
     */
    suspend fun disconnect(connectorId: String): OAuthDisconnectResult {
        val connector = ConnectorCatalog.require(connectorId)
        val pendingCleared = stateStore.discardConnector(connectorId)
        val removed: Pair<OAuthTokenGrant?, Boolean> = synchronized(lock) {
            val record = record(connectorId)
            val oldGrant = record.grant
            record.grant = null
            record.refreshing = false
            record.expiredReason = null
            record.generation++
            val cleared = try {
                store.clear(connectorId)
                true
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }
            oldGrant to cleared
        }
        val grant = removed.first
        val localCleared = removed.second
        if (grant == null) {
            return OAuthDisconnectResult(
                connectorId = connectorId,
                status = OAuthSessionStatus.DISCONNECTED,
                localSessionCleared = localCleared,
                pendingAuthorizationsCleared = pendingCleared,
                remoteRevocation = RemoteRevocationOutcome.NO_SESSION,
            )
        }
        val endpoint = connector.revocationEndpoint
        val clientId = configFor(connectorId).clientId?.trim()?.takeIf {
            ConnectorCatalog.isUsableClientId(it)
        }
        if (endpoint == null || clientId == null) {
            return OAuthDisconnectResult(
                connectorId = connectorId,
                status = OAuthSessionStatus.DISCONNECTED,
                localSessionCleared = localCleared,
                pendingAuthorizationsCleared = pendingCleared,
                remoteRevocation = RemoteRevocationOutcome.NOT_APPLICABLE,
            )
        }
        val token = grant.refreshToken ?: grant.accessToken
        val hint = if (grant.refreshToken != null) "refresh_token" else "access_token"
        val revoked = try {
            transport.revoke(
                OAuthRevokeRequest(
                    connectorId = connectorId,
                    clientId = clientId,
                    revocationEndpoint = endpoint,
                    token = token,
                    tokenTypeHint = hint,
                )
            )
            RemoteRevocationOutcome.REVOKED
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            RemoteRevocationOutcome.FAILED
        }
        return OAuthDisconnectResult(
            connectorId = connectorId,
            status = OAuthSessionStatus.DISCONNECTED,
            localSessionCleared = localCleared,
            pendingAuthorizationsCleared = pendingCleared,
            remoteRevocation = revoked,
        )
    }

    // ---- internal helpers -------------------------------------------------

    private sealed interface RefreshPreparation {
        data class Ready(
            val grant: OAuthTokenGrant,
            val refreshToken: String,
            val clientId: String,
            val generation: Long,
            val tokenEndpoint: String,
        ) : RefreshPreparation

        data class NotNeeded(val grant: OAuthTokenGrant) : RefreshPreparation
    }

    /** Must be called while holding [lock]. */
    private fun dropGrantLocked(connectorId: String, record: SessionRecord, reason: String) {
        record.grant = null
        record.refreshing = false
        record.expiredReason = reason
        record.generation++
        runCatching { store.clear(connectorId) }
    }

    private fun buildAuthorizationUrl(
        connector: OAuthConnector,
        clientId: String,
        redirectUri: String,
        scopes: List<String>,
        state: String,
        challenge: String,
    ): String {
        val parameters = ArrayList<Pair<String, String>>()
        parameters += "response_type" to "code"
        parameters += connector.clientIdParameterName to clientId
        parameters += "redirect_uri" to redirectUri
        val scopeParameter = connector.scopeParameterName
        if (scopeParameter != null && scopes.isNotEmpty()) {
            parameters += scopeParameter to scopes.joinToString(connector.scopeSeparator)
        }
        parameters += "state" to state
        parameters += "code_challenge" to challenge
        parameters += "code_challenge_method" to OAuthPkce.CHALLENGE_METHOD
        for ((key, value) in connector.extraAuthorizationParameters) {
            parameters += key to value
        }
        val query = parameters.joinToString("&") { (key, value) ->
            "${percentEncode(key)}=${percentEncode(value)}"
        }
        return buildString {
            append(connector.authorizationEndpoint)
            append('?')
            append(query)
            connector.authorizationFragment?.let {
                append('#')
                append(it)
            }
        }
    }

    private fun validateRedirectUri(value: String): String {
        require(value.isNotEmpty() && value.length <= 2048) { "redirect_uri is empty or too long" }
        require(value.none { it.isWhitespace() || it.code < 0x21 || it.code > 0x7E }) {
            "redirect_uri contains invalid characters"
        }
        val uri = try {
            URI(value)
        } catch (_: Exception) {
            throw IllegalArgumentException("redirect_uri is not a valid URI")
        }
        val scheme = uri.scheme?.lowercase() ?: throw IllegalArgumentException("redirect_uri needs a scheme")
        require(uri.rawUserInfo == null) { "redirect_uri must not contain user info" }
        require(uri.rawFragment == null) { "redirect_uri must not contain a fragment" }
        require(uri.rawQuery == null) { "redirect_uri must not contain a query" }
        require(!uri.rawAuthority.isNullOrEmpty()) { "redirect_uri needs an authority" }
        val host = uri.host
        require(!host.isNullOrBlank()) { "redirect_uri needs a host" }
        require(uri.port == -1 || uri.port in 1..65535) { "redirect_uri has an invalid port" }
        when (scheme) {
            "https" -> Unit
            "http" -> {
                require(host.lowercase() in loopbackHosts) {
                    "cleartext redirect_uri is only allowed on loopback"
                }
                require(uri.port in 1..65535) { "loopback redirect_uri needs an explicit port" }
            }
            else -> {
                require(scheme in customSchemes) { "redirect_uri scheme is not allowed: $scheme" }
                require(uri.port == -1) { "custom scheme redirect_uri must not contain a port" }
            }
        }
        return value
    }

    private fun sameRedirectBase(callback: URI, expectedValue: String): Boolean {
        if (callback.rawUserInfo != null) return false
        val expected = try {
            URI(expectedValue)
        } catch (_: Exception) {
            return false
        }
        if (!callback.scheme.equals(expected.scheme, ignoreCase = true)) return false
        val callbackHost = callback.host?.lowercase() ?: return false
        val expectedHost = expected.host?.lowercase() ?: return false
        if (callbackHost != expectedHost) return false
        if (effectivePort(callback) != effectivePort(expected)) return false
        return (callback.rawPath ?: "") == (expected.rawPath ?: "")
    }

    private fun effectivePort(uri: URI): Int {
        if (uri.port != -1) return uri.port
        return when (uri.scheme?.lowercase()) {
            "https" -> 443
            "http" -> 80
            else -> -1
        }
    }

    private fun sanitizeDescription(value: String): String =
        value.filter {
            !it.isISOControl() && !Character.isSurrogate(it) &&
                Character.getType(it).toByte() != Character.FORMAT
        }.take(512)

    private fun isValidAuthorizationCode(code: String): Boolean =
        code.length in 1..4096 && code.all { it.code in 0x21..0x7E }

    private fun isValidScopeValue(scope: String): Boolean =
        scope.length in 1..512 && scope.all { it.code in 0x21..0x7E }

    private fun grantFromResponse(
        response: OAuthTokenResponse,
        requestedScopes: Set<String>,
        now: Long,
        previous: OAuthTokenGrant?,
    ): OAuthTokenGrant {
        val bearer = response.accessToken
        if (!isValidTokenValue(bearer)) {
            throw OAuthTransportException("invalid_token_response", "access_token is missing or malformed")
        }
        val tokenType = response.tokenType.trim().ifEmpty { "Bearer" }
        if (!tokenType.equals("Bearer", ignoreCase = true)) {
            throw OAuthTransportException("unsupported_token_type", "Only Bearer tokens are supported")
        }
        val newRefresh = response.refreshToken?.also {
            if (!isValidTokenValue(it)) {
                throw OAuthTransportException("invalid_token_response", "refresh_token is malformed")
            }
        }
        val expiresIn = response.expiresInSeconds?.also {
            if (it <= 0 || it > MAX_TOKEN_LIFETIME_SECONDS) {
                throw OAuthTransportException("invalid_token_response", "expires_in is out of range")
            }
        }
        val refreshExpiresIn = response.refreshTokenExpiresInSeconds?.also {
            if (it <= 0 || it > MAX_REFRESH_LIFETIME_SECONDS) {
                throw OAuthTransportException("invalid_token_response", "refresh_token_expires_in is out of range")
            }
        }
        val scopes = response.scopes?.let { raw ->
            val nonBlank = raw.filter { it.isNotBlank() }
            if (nonBlank.isEmpty()) {
                requestedScopes
            } else {
                if (nonBlank.any { !isValidScopeValue(it) }) {
                    throw OAuthTransportException("invalid_scope", "provider returned a malformed scope")
                }
                nonBlank.toSet()
            }
        } ?: requestedScopes
        val accessExpiry = expiresIn?.let { addSeconds(now, it) }
        val refreshToken = newRefresh ?: previous?.refreshToken
        val refreshExpiry = when {
            refreshExpiresIn != null -> addSeconds(now, refreshExpiresIn)
            newRefresh == null -> previous?.refreshTokenExpiresAtMillis
            else -> null
        }
        val token = response.accessToken
        return OAuthTokenGrant(
            accessToken = token,
            tokenType = "Bearer",
            refreshToken = refreshToken,
            expiresAtMillis = accessExpiry,
            refreshTokenExpiresAtMillis = refreshExpiry,
            scopes = scopes,
        )
    }

    private fun addSeconds(now: Long, seconds: Long): Long {
        val millis = if (seconds > Long.MAX_VALUE / 1000) Long.MAX_VALUE
        else if (seconds < Long.MIN_VALUE / 1000) Long.MIN_VALUE
        else seconds * 1000
        return saturatingAdd(now, millis)
    }

    private fun saturatingAdd(left: Long, right: Long): Long = try {
        Math.addExact(left, right)
    } catch (_: ArithmeticException) {
        if (right >= 0) Long.MAX_VALUE else Long.MIN_VALUE
    }

    private fun needsRefresh(grant: OAuthTokenGrant, now: Long): Boolean {
        val expiry = grant.expiresAtMillis ?: return false
        return saturatingAdd(now, refreshSkewMillis) >= expiry
    }

    private fun isExpired(grant: OAuthTokenGrant, now: Long): Boolean =
        grant.expiresAtMillis?.let { now >= it } ?: false

    private fun canRefresh(grant: OAuthTokenGrant, now: Long): Boolean =
        grant.refreshToken != null &&
            (grant.refreshTokenExpiresAtMillis == null || now < grant.refreshTokenExpiresAtMillis)

    private fun isValidTokenValue(value: String): Boolean =
        value.length in 1..8192 && value.all { it.code in 0x21..0x7E }
}

/**
 * Default transport for public-client (PKCE, no client secret) connectors whose
 * token endpoints use form-encoded requests: Slack, the Google Workspace
 * connectors and Linear. Connectors marked `requiresBroker` are rejected before
 * any network request so a client secret can never be silently embedded here.
 */
class OAuthHttpTokenTransport(http: OkHttpClient = CoreHttp.shared) : OAuthTokenTransport {
    private val http: OkHttpClient = http.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .build()

    override suspend fun exchange(request: OAuthTokenRequest): OAuthTokenResponse {
        if (request.grantType != "authorization_code") {
            throw OAuthTransportException("invalid_request", "exchange requires grant_type=authorization_code")
        }
        val connector = directConnector(request.connectorId)
        if (request.tokenEndpoint != connector.tokenEndpoint) {
            throw OAuthTransportException("invalid_endpoint", "token endpoint does not match catalog")
        }
        val code = request.code?.takeIf { it.isNotBlank() }
            ?: throw OAuthTransportException("invalid_request", "missing authorization code")
        val verifier = request.codeVerifier?.takeIf { OAuthPkce.isValidVerifier(it) }
            ?: throw OAuthTransportException("invalid_request", "missing or invalid code_verifier")
        val redirect = request.redirectUri?.takeIf { it.isNotBlank() }
            ?: throw OAuthTransportException("invalid_request", "missing redirect_uri")
        val form = FormBody.Builder()
            .add("grant_type", "authorization_code")
            .add("client_id", request.clientId)
            .add("code", code)
            .add("redirect_uri", redirect)
            .add("code_verifier", verifier)
            .build()
        return parseTokenResponse(connector.id, postForm(connector.tokenEndpoint, form))
    }

    override suspend fun refresh(request: OAuthTokenRequest): OAuthTokenResponse {
        if (request.grantType != "refresh_token") {
            throw OAuthTransportException("invalid_request", "refresh requires grant_type=refresh_token")
        }
        val connector = directConnector(request.connectorId)
        val endpoint = connector.effectiveRefreshEndpoint
        if (request.tokenEndpoint != endpoint) {
            throw OAuthTransportException("invalid_endpoint", "refresh endpoint does not match catalog")
        }
        val refreshToken = request.refreshToken?.takeIf { it.isNotBlank() }
            ?: throw OAuthTransportException("invalid_request", "missing refresh_token")
        val form = FormBody.Builder()
            .add("grant_type", "refresh_token")
            .add("refresh_token", refreshToken)
            .add("client_id", request.clientId)
            .build()
        return parseTokenResponse(connector.id, postForm(endpoint, form))
    }

    override suspend fun revoke(request: OAuthRevokeRequest) {
        val connector = directConnector(request.connectorId)
        val endpoint = request.revocationEndpoint
        if (connector.revocationEndpoint == null || endpoint != connector.revocationEndpoint) {
            throw OAuthTransportException("invalid_endpoint", "revocation endpoint does not match catalog")
        }
        val builder = FormBody.Builder().add("token", request.token)
        request.tokenTypeHint?.let { builder.add("token_type_hint", it) }
        val body = postForm(endpoint, builder.build())
        val parsed = runCatching { CoreJson.parseToJsonElement(body).jsonObject }.getOrNull()
        if (parsed != null) {
            val ok = (parsed["ok"] as? JsonPrimitive)?.booleanOrNull
            if (ok == false) {
                throw OAuthTransportException(parsed.stringValue("error") ?: "revoke_failed")
            }
            parsed.stringValue("error")?.let { error ->
                throw OAuthTransportException(error, parsed.stringValue("error_description"))
            }
        }
    }

    private fun directConnector(connectorId: String): OAuthConnector {
        val connector = try {
            ConnectorCatalog.require(connectorId)
        } catch (e: IllegalArgumentException) {
            throw OAuthTransportException("unknown_connector", "Unknown connector", cause = e)
        }
        if (!connector.supportsPkce || connector.requiresBroker) {
            throw OAuthTransportException(
                "broker_required",
                "${connector.id} requires a confidential broker and cannot use the public PKCE transport",
            )
        }
        if (connector.tokenRequestStyle != TokenRequestStyle.FORM_URLENCODED) {
            throw OAuthTransportException("unsupported_token_style", "Only form-encoded public token endpoints are built in")
        }
        return connector
    }

    private suspend fun postForm(endpoint: String, form: FormBody): String {
        val url = endpoint.toHttpUrlOrNull()
            ?: throw OAuthTransportException("invalid_endpoint", "endpoint is not a valid URL")
        if (!url.isHttps || url.username.isNotEmpty() || url.password.isNotEmpty() ||
            url.fragment != null || url.query != null
        ) {
            throw OAuthTransportException("invalid_endpoint", "endpoint must be a clean https URL")
        }
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .post(form)
            .build()
        return try {
            withContext(Dispatchers.IO) {
                http.newCall(request).awaitResponse().use { response ->
                    val body = response.peekBody(MAX_RESPONSE_BYTES).string()
                    if (!response.isSuccessful) {
                        val parsed = runCatching { CoreJson.parseToJsonElement(body).jsonObject }.getOrNull()
                        val error = parsed?.stringValue("error")
                            ?: parsed?.stringValue("error_code")
                            ?: "http_${response.code}"
                        val description = parsed?.stringValue("error_description")
                            ?: parsed?.stringValue("error_msg")
                            ?: parsed?.stringValue("msg")
                        throw OAuthTransportException(error, description, response.code)
                    }
                    body
                }
            }
        } catch (e: OAuthTransportException) {
            throw e
        } catch (e: IOException) {
            throw OAuthTransportException(null, "network_error", null, e)
        }
    }

    private fun parseTokenResponse(connectorId: String, raw: String): OAuthTokenResponse {
        val root = try {
            CoreJson.parseToJsonElement(raw).jsonObject
        } catch (e: Exception) {
            throw OAuthTransportException("invalid_response", "token endpoint did not return JSON", null, e)
        }
        if (connectorId == ConnectorCatalog.SLACK) return parseSlackResponse(root)
        root.stringValue("error")?.let { error ->
            throw OAuthTransportException(error, root.stringValue("error_description"))
        }
        val numericCode = root.numberValue("code")
        if (numericCode != null && numericCode != 0L) {
            throw OAuthTransportException(
                root.stringValue("error") ?: "provider_error_$numericCode",
                root.stringValue("msg") ?: root.stringValue("error_description"),
            )
        }
        return readToken(holder = root, root = root)
    }

    private fun parseSlackResponse(root: JsonObject): OAuthTokenResponse {
        val ok = (root["ok"] as? JsonPrimitive)?.booleanOrNull
        if (ok != true) {
            throw OAuthTransportException(
                root.stringValue("error") ?: "slack_oauth_failed",
                root.stringValue("error_description") ?: root.stringValue("warning"),
            )
        }
        val user = root["authed_user"] as? JsonObject
        val holder = if (user != null && user.stringValue("access_token") != null) user else root
        val token = holder.stringValue("access_token")
            ?: throw OAuthTransportException("invalid_response", "Slack response omitted access_token")
        val refreshToken = holder.stringValue("refresh_token") ?: root.stringValue("refresh_token")
        val expiresIn = holder.numberValue("expires_in") ?: root.numberValue("expires_in")
        val refreshExpiresIn = holder.numberValue("refresh_token_expires_in")
            ?: root.numberValue("refresh_token_expires_in")
        val scopes = parseScopes(holder["scope"] ?: root["scope"])
        return OAuthTokenResponse(
            accessToken = token,
            tokenType = "Bearer",
            refreshToken = refreshToken,
            expiresInSeconds = expiresIn,
            refreshTokenExpiresInSeconds = refreshExpiresIn,
            scopes = scopes,
        )
    }

    private fun readToken(holder: JsonObject, root: JsonObject): OAuthTokenResponse {
        val token = holder.stringValue("access_token")
            ?: throw OAuthTransportException("invalid_response", "missing access_token")
        val typeValue = holder.stringValue("token_type") ?: "Bearer"
        val tokenType = when {
            typeValue.equals("bearer", ignoreCase = true) -> "Bearer"
            typeValue.equals("bot", ignoreCase = true) -> "Bearer"
            typeValue.equals("user", ignoreCase = true) -> "Bearer"
            else -> typeValue
        }
        return OAuthTokenResponse(
            accessToken = token,
            tokenType = tokenType,
            refreshToken = holder.stringValue("refresh_token"),
            expiresInSeconds = holder.numberValue("expires_in"),
            refreshTokenExpiresInSeconds = holder.numberValue("refresh_token_expires_in"),
            scopes = parseScopes(holder["scope"] ?: root["scope"]),
        )
    }

    private fun parseScopes(element: JsonElement?): Set<String>? = when (element) {
        null -> null
        is JsonArray -> element.mapNotNull { item ->
            val primitive = item as? JsonPrimitive ?: return@mapNotNull null
            if (!primitive.isString) return@mapNotNull null
            primitive.content.trim().takeIf { it.isNotEmpty() }
        }.toSet().takeIf { it.isNotEmpty() }
        is JsonPrimitive -> if (!element.isString) {
            null
        } else {
            element.content.split(Regex("[,\\s]+"))
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .toSet()
                .takeIf { it.isNotEmpty() }
        }
        else -> null
    }

    private companion object {
        const val MAX_RESPONSE_BYTES = 64L * 1024
    }
}

// ---- strict URI / query helpers ------------------------------------------------

private const val MAX_CALLBACK_LENGTH = 8192
private const val HEX_DIGITS = "0123456789ABCDEF"

private val schemePattern = Regex("^[a-z][a-z0-9+.-]*$")
private val errorCodePattern = Regex("^[a-z][a-z0-9_]{0,63}$")
private val loopbackHosts = setOf("127.0.0.1", "localhost", "::1", "[::1]")

private fun percentEncode(value: String): String {
    val bytes = value.toByteArray(Charsets.UTF_8)
    val out = StringBuilder(bytes.size * 3)
    for (byte in bytes) {
        val code = byte.toInt() and 0xFF
        val ch = code.toChar()
        val unreserved = ch in 'A'..'Z' || ch in 'a'..'z' || ch in '0'..'9' ||
            ch == '-' || ch == '.' || ch == '_' || ch == '~'
        if (unreserved) {
            out.append(ch)
        } else {
            out.append('%')
            out.append(HEX_DIGITS[code ushr 4])
            out.append(HEX_DIGITS[code and 0x0F])
        }
    }
    return out.toString()
}

private fun percentDecode(value: String): String? {
    val out = ByteArrayOutputStream(value.length)
    var index = 0
    while (index < value.length) {
        val ch = value[index]
        if (ch == '%') {
            if (index + 2 >= value.length) return null
            val high = Character.digit(value[index + 1], 16)
            val low = Character.digit(value[index + 2], 16)
            if (high < 0 || low < 0) return null
            out.write((high shl 4) or low)
            index += 3
        } else {
            val code = ch.code
            if (code !in 0x20..0x7E) return null
            out.write(code)
            index++
        }
    }
    return try {
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        decoder.decode(ByteBuffer.wrap(out.toByteArray())).toString()
    } catch (_: CharacterCodingException) {
        null
    }
}

private fun parseQuery(rawQuery: String): List<Pair<String, String>>? {
    if (rawQuery.isEmpty()) return emptyList()
    val pairs = ArrayList<Pair<String, String>>()
    for (part in rawQuery.split('&')) {
        if (part.isEmpty()) return null
        val separator = part.indexOf('=')
        val rawName = if (separator < 0) part else part.substring(0, separator)
        val rawValue = if (separator < 0) "" else part.substring(separator + 1)
        val name = percentDecode(rawName) ?: return null
        val value = percentDecode(rawValue) ?: return null
        if (name.isEmpty()) return null
        pairs += name to value
    }
    return pairs
}

private fun JsonObject.stringValue(key: String): String? =
    (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

private fun JsonObject.numberValue(key: String): Long? {
    val primitive = this[key] as? JsonPrimitive ?: return null
    if (!primitive.isString) {
        return primitive.longOrNull ?: primitive.doubleOrNull?.takeIf { it.isFinite() }?.toLong()
    }
    return primitive.content.toLongOrNull()
        ?: primitive.content.toDoubleOrNull()?.takeIf { it.isFinite() }?.toLong()
}
