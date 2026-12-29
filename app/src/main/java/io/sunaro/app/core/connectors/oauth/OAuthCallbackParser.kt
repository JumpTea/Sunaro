// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.connectors.oauth

import java.io.ByteArrayOutputStream
import java.net.URI
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

internal class OAuthCallbackParser(
    private val customSchemes: Set<String>,
    private val stateStore: OAuthStateStore,
    private val clock: () -> Long
) {
    fun validSchemes(): Boolean = customSchemes.all { schemePattern.matches(it) }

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
        val params = parseOAuthQuery(rawQuery)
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

        val codes = params.filter {
            it.first == "code" || (pending.connectorId == ConnectorCatalog.DINGTALK && it.first == "authCode")
        }.map { it.second }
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

    fun buildAuthorizationUrl(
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
        if (connector.supportsPkce) {
            parameters += "code_challenge" to challenge
            parameters += "code_challenge_method" to OAuthPkce.CHALLENGE_METHOD
        }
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

    fun validateRedirectUri(value: String): String {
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

    fun isValidAuthorizationCode(code: String): Boolean =
        code.length in 1..4096 && code.all { it.code in 0x21..0x7E }

    fun isValidScopeValue(scope: String): Boolean =
        scope.length in 1..512 && scope.all { it.code in 0x21..0x7E }
}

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

internal fun parseOAuthQuery(rawQuery: String): List<Pair<String, String>>? {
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
