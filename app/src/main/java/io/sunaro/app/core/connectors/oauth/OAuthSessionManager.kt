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
