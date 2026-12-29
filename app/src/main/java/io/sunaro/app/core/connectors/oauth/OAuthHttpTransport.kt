// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.connectors.oauth

import io.sunaro.app.core.store.CoreHttp
import io.sunaro.app.core.store.CoreJson
import io.sunaro.app.core.store.awaitResponse
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.MediaType.Companion.toMediaType
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.net.URI

internal fun validBrokerUrl(value: String): Boolean = runCatching {
    val url = URI(value)
    value.length <= 2048 && url.scheme == "https" && !url.host.isNullOrBlank() &&
        url.rawUserInfo == null && url.rawQuery == null && url.rawFragment == null &&
        (url.port == -1 || url.port in 1..65535) && url.normalize() == url &&
        url.rawPath.split('/').none { it == "." || it == ".." } &&
        url.rawPath.matches(Regex("(?:/[A-Za-z0-9._/-]*)?")) && value.toHttpUrlOrNull()?.isHttps == true
}.getOrDefault(false)

/** The direct transport is public PKCE only. A configured broker gets a fixed, minimal JSON envelope. */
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
        if (request.brokerUrl != null) return postBroker(request, refresh = false)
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
        return parseTokenResponse(connector.id, post(connector.tokenEndpoint, form))
    }

    override suspend fun refresh(request: OAuthTokenRequest): OAuthTokenResponse {
        if (request.grantType != "refresh_token") {
            throw OAuthTransportException("invalid_request", "refresh requires grant_type=refresh_token")
        }
        if (request.brokerUrl != null) return postBroker(request, refresh = true)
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
        return parseTokenResponse(connector.id, post(endpoint, form))
    }

    override suspend fun revoke(request: OAuthRevokeRequest) {
        val connector = directConnector(request.connectorId)
        val endpoint = request.revocationEndpoint
        if (connector.revocationEndpoint == null || endpoint != connector.revocationEndpoint) {
            throw OAuthTransportException("invalid_endpoint", "revocation endpoint does not match catalog")
        }
        val builder = FormBody.Builder().add("token", request.token)
        request.tokenTypeHint?.let { builder.add("token_type_hint", it) }
        val body = post(endpoint, builder.build())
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

    private suspend fun postBroker(request: OAuthTokenRequest, refresh: Boolean): OAuthTokenResponse {
        val base = request.brokerUrl?.takeIf(::validBrokerUrl)
            ?: throw OAuthTransportException("invalid_endpoint", "invalid broker URL")
        val connector = ConnectorCatalog.find(request.connectorId)
            ?: throw OAuthTransportException("unknown_connector")
        val expected = if (refresh) connector.effectiveRefreshEndpoint else connector.tokenEndpoint
        if (expected != request.tokenEndpoint || connector.id !in ConnectorCatalog.brokerIds) {
            throw OAuthTransportException("invalid_endpoint")
        }
        val json = buildJsonObject {
            put("connector_id", connector.id)
            put("grant_type", request.grantType)
            if (refresh) {
                if (request.refreshToken.isNullOrBlank()) throw OAuthTransportException("invalid_request")
                put("refresh_token", request.refreshToken)
            } else {
                if (request.code.isNullOrBlank() || !ConnectorLoopbackCallback.allowedRedirect(request.redirectUri)) {
                    throw OAuthTransportException("invalid_request")
                }
                put("code", request.code)
                put("redirect_uri", request.redirectUri)
                if (connector.supportsPkce) {
                    val verifier = request.codeVerifier?.takeIf(OAuthPkce::isValidVerifier)
                        ?: throw OAuthTransportException("invalid_request")
                    put("code_verifier", verifier)
                }
            }
        }
        val endpoint = base.trimEnd('/') + if (refresh) "/oauth/refresh" else "/oauth/token"
        val raw = post(endpoint, json.toString().toRequestBody("application/json".toMediaType()))
        return parseTokenResponse(connector.id, raw, normalized = true)
    }

    private suspend fun post(endpoint: String, form: RequestBody): String {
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

    private fun parseTokenResponse(connectorId: String, raw: String, normalized: Boolean = false): OAuthTokenResponse {
        val root = try {
            CoreJson.parseToJsonElement(raw).jsonObject
        } catch (e: Exception) {
            throw OAuthTransportException("invalid_response", "token endpoint did not return JSON", null, e)
        }
        if (!normalized && connectorId == ConnectorCatalog.SLACK) return parseSlackResponse(root)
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
