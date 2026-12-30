// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.connectors.oauth

import java.net.URI
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Standard OAuth 2.0 authorization-code + PKCE (S256) session manager.
 *
 * - Builds authorization URLs only for READY connectors, with S256 where supported.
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
    private val callbackParser = OAuthCallbackParser(customSchemes, stateStore, clock)
    private val lock = Any()
    private val records = HashMap<String, SessionRecord>()
    private val refreshLocks = ConcurrentHashMap<String, Mutex>()

    init {
        require(stateTtlMillis > 0) { "stateTtlMillis must be positive" }
        require(refreshSkewMillis >= 0) { "refreshSkewMillis must not be negative" }
        require(callbackParser.validSchemes()) { "Invalid custom redirect scheme" }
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
        return ConnectorCatalog.setup(connector, config.clientId, config.hasBroker)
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
        val setup = ConnectorCatalog.setup(connector, config.clientId, config.hasBroker)
        if (setup.state != ConnectorSetupState.READY) return OAuthStart.NeedsSetup(setup)
        val clientId = config.clientId?.trim()
        if (!ConnectorCatalog.isUsableClientId(clientId)) return OAuthStart.NeedsSetup(setup)
        val validatedRedirect = callbackParser.validateRedirectUri(redirectUri)
        if (config.brokerUrl != null) require(ConnectorLoopbackCallback.allowedRedirect(validatedRedirect))
        val requested = connector.authorizationScopes(approvedActionIds)
        val scopes = if (connectorId == ConnectorCatalog.DINGTALK) connector.readOnlyActions.first().scopes else requested
        val now = clock()
        val pending = stateStore.issue(connectorId, validatedRedirect, scopes, now, stateTtlMillis, random)
        synchronized(lock) {
            val record = record(connectorId)
            record.generation++
            record.refreshing = false
        }
        val url = callbackParser.buildAuthorizationUrl(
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
    fun handleCallback(callbackUri: String): OAuthCallbackResult = callbackParser.handleCallback(callbackUri)

    internal fun cancelPending(connectorId: String) {
        stateStore.discardConnector(connectorId)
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
        if (!callbackParser.isValidAuthorizationCode(callback.code)) {
            throw OAuthException.CallbackRejected(CallbackRejectionReason.INVALID_CODE)
        }
        if (!OAuthPkce.isValidVerifier(callback.verifier)) {
            throw OAuthException.CallbackRejected(CallbackRejectionReason.MALFORMED_CALLBACK, "code_verifier")
        }
        val validatedRedirect = try {
            callbackParser.validateRedirectUri(callback.redirectUri)
        } catch (e: IllegalArgumentException) {
            throw OAuthException.CallbackRejected(CallbackRejectionReason.REDIRECT_URI_MISMATCH, e.message)
        }
        if (callback.scopes.isEmpty() || callback.scopes.any { !callbackParser.isValidScopeValue(it) }) {
            throw OAuthException.CallbackRejected(CallbackRejectionReason.MALFORMED_CALLBACK, "scopes")
        }
        val config = configFor(connectorId)
        val setup = ConnectorCatalog.setup(connector, config.clientId, config.hasBroker)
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
            codeVerifier = callback.verifier.takeIf { connector.supportsPkce },
            brokerUrl = config.brokerUrl,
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
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        val newGrant = try {
            grantFromResponse(response, callback.scopes.toSet(), clock(), null).copy(brokerUrl = config.brokerUrl)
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

    /** Changes on disconnect, login and grant rotation, even when the new scopes are identical. */
    internal fun sessionRevision(connectorId: String): Long = synchronized(lock) { record(connectorId).generation }

    /** An explicit write may use only the live grant the foreground user reviewed. Never refresh into a new session. */
    internal fun approvedAccessToken(connectorId: String, revision: Long): String = synchronized(lock) {
        val current = record(connectorId)
        val grant = current.grant
        if (current.generation != revision || current.refreshing || grant == null || isExpired(grant, clock())) {
            throw OAuthException.StaleSession(connectorId)
        }
        grant.accessToken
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
            val setup = ConnectorCatalog.setup(connector, config.clientId, config.hasBroker)
            if (setup.state != ConnectorSetupState.READY) throw OAuthException.ConfigurationRequired(setup)
            val clientId = config.clientId?.trim()
            if (!ConnectorCatalog.isUsableClientId(clientId)) throw OAuthException.ConfigurationRequired(setup)
            // A changed default must never forward an existing refresh token to a different broker.
            if (grant.brokerUrl != config.brokerUrl) {
                throw OAuthException.ReauthenticationRequired(connectorId, "broker_changed")
            }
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
            brokerUrl = ready.grant.brokerUrl,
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
                if (nonBlank.any { !callbackParser.isValidScopeValue(it) }) {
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
            brokerUrl = previous?.brokerUrl,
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
