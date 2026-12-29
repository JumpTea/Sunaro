// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.connectors.oauth

import io.sunaro.app.core.store.CoreJson
import io.sunaro.app.core.store.SecretStore
import kotlinx.serialization.Serializable

/** Local configuration for one connector. A null/blank [clientId] keeps the connector in guided setup. */
data class OAuthClientConfig(
    val connectorId: String,
    val clientId: String? = null,
    val brokerConfigured: Boolean = false,
    val brokerUrl: String? = null,
) {
    init {
        require(brokerUrl == null || validBrokerUrl(brokerUrl)) { "Invalid OAuth broker URL" }
    }
    internal val hasBroker get() = brokerConfigured || brokerUrl != null
}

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
    val brokerUrl: String? = null,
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
    val brokerUrl: String? = null,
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
