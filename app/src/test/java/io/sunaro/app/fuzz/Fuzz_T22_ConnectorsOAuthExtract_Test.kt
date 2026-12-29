// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.fuzz

import io.sunaro.app.core.connectors.extract.FormFieldKind
import io.sunaro.app.core.connectors.extract.FormPreviewState
import io.sunaro.app.core.connectors.extract.MailFormExtractor
import io.sunaro.app.core.connectors.extract.TripItineraryExtractor
import io.sunaro.app.core.connectors.oauth.CallbackRejectionReason
import io.sunaro.app.core.connectors.oauth.ConnectorAction
import io.sunaro.app.core.connectors.oauth.ConnectorActionAccess
import io.sunaro.app.core.connectors.oauth.ConnectorCatalog
import io.sunaro.app.core.connectors.oauth.ConnectorSetupState
import io.sunaro.app.core.connectors.oauth.InMemoryOAuthTokenStore
import io.sunaro.app.core.connectors.oauth.OAuthAuthorizationRequest
import io.sunaro.app.core.connectors.oauth.OAuthCallbackResult
import io.sunaro.app.core.connectors.oauth.OAuthClientConfig
import io.sunaro.app.core.connectors.oauth.OAuthCompletion
import io.sunaro.app.core.connectors.oauth.OAuthConnector
import io.sunaro.app.core.connectors.oauth.OAuthException
import io.sunaro.app.core.connectors.oauth.OAuthHttpTokenTransport
import io.sunaro.app.core.connectors.oauth.OAuthPkce
import io.sunaro.app.core.connectors.oauth.OAuthRevokeRequest
import io.sunaro.app.core.connectors.oauth.OAuthSessionManager
import io.sunaro.app.core.connectors.oauth.OAuthSessionSnapshot
import io.sunaro.app.core.connectors.oauth.OAuthSessionStatus
import io.sunaro.app.core.connectors.oauth.OAuthStart
import io.sunaro.app.core.connectors.oauth.OAuthStateStore
import io.sunaro.app.core.connectors.oauth.OAuthTokenGrant
import io.sunaro.app.core.connectors.oauth.OAuthTokenRequest
import io.sunaro.app.core.connectors.oauth.OAuthTokenResponse
import io.sunaro.app.core.connectors.oauth.OAuthTokenStore
import io.sunaro.app.core.connectors.oauth.OAuthTokenTransport
import io.sunaro.app.core.connectors.oauth.OAuthTransportException
import io.sunaro.app.core.connectors.oauth.PendingOAuthAuthorization
import io.sunaro.app.core.connectors.oauth.RemoteRevocationOutcome
import java.math.BigInteger
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Base64
import kotlin.random.Random
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * T22_ConnectorsOAuthExtract fuzz suite.
 *
 * Targets:
 *  - ConnectorCatalog.kt
 *  - OAuthPkce.kt
 *  - OAuthSessionManager.kt
 *  - MailFormPreview.kt
 *  - TripItineraryExtractor.kt
 *
 * Everything here is pure JVM/Kotlin (no android.content.Context, Bitmap, Uri or Log).
 * Each test uses fixed-seed mutation loops (200..500 rounds) and records invariant
 * violations so a failing test pinpoints the exact malformed input.
 */
class Fuzz_T22_ConnectorsOAuthExtract_Test {

    // ---------------------------------------------------------------------
    // shared fuzz helpers
    // ---------------------------------------------------------------------

    private class Violations(val label: String) {
        private val items = ArrayList<String>()

        fun add(message: String) {
            if (items.size < 10) items += message
        }

        fun assertClean() {
            if (items.isNotEmpty()) {
                fail("$label detected ${items.size} violation(s):\n" + items.joinToString("\n") { "  - $it" })
            }
        }
    }

    private class FakeTransport : OAuthTokenTransport {
        val exchanges = ArrayList<OAuthTokenRequest>()
        val refreshes = ArrayList<OAuthTokenRequest>()
        val revocations = ArrayList<OAuthRevokeRequest>()
        var onExchange: suspend (OAuthTokenRequest) -> OAuthTokenResponse = { error("unexpected exchange") }
        var onRefresh: suspend (OAuthTokenRequest) -> OAuthTokenResponse = { error("unexpected refresh") }
        var onRevoke: suspend (OAuthRevokeRequest) -> Unit = { }

        override suspend fun exchange(request: OAuthTokenRequest): OAuthTokenResponse {
            exchanges += request
            return onExchange(request)
        }

        override suspend fun refresh(request: OAuthTokenRequest): OAuthTokenResponse {
            refreshes += request
            return onRefresh(request)
        }

        override suspend fun revoke(request: OAuthRevokeRequest) {
            revocations += request
            onRevoke(request)
        }
    }

    private companion object {
        const val BASE_SEED = 0x722A
        const val FIXED_NOW = 1_700_000_000_000L
        const val DEFAULT_TTL = 10 * 60_000L
        const val SECRET_CLIENT_ID = "fuzz-client-1234567890"
        const val VALID_REDIRECT = "sunaro://oauth/callback"
        const val HTTPS_REDIRECT = "https://app.sunaro.test/oauth/callback"

        val NASTY_TOKENS = listOf(
            "", " ", "\t", "\n", "\r\n", "\u0000", "\u0001\u0007\u001B", "\u007F",
            "\u0080\u009F", "\u3000", "\u202E", "\u202A\u200F", "\u2066\u2069", "\uFEFF", "\uFFFD",
            "😀", "👨‍👩‍👧‍👦", "\uD83D", "\uDE00", "a\uD83D", "\uDE00b",
            "报名", "截止", "姓名", "地点", "已取消", "活动", "问卷",
            "deadline", "optional", "student name", "2026-05-10", "May 10, 2026",
            "25:99", "99:99:99", "2026-02-30", "9999-12-31", "0000-01-01",
            "../../etc/passwd", "..\\..\\windows", "sunaro://oauth/callback",
            "https://example.com/cb", "%", "%2", "%ZZ", "%00", "%E0%A4%A",
            "&", "&&", "=", "?", "#", ";", "、", ",",
            "state", "code", "error", "error_description", "redirect_uri", "client_id", "scope",
            "NaN", "Infinity", "-1", "0", "9223372036854775807", "😀😀😀😀",
            "MU1234", "JL874", "G101", "D302", "Hotel", "会议", "接机", "11:00-12:30"
        )

        const val BASE64URL_ALPHABET =
            "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"

        fun show(value: String?, max: Int = 140): String {
            if (value == null) return "null"
            val sb = StringBuilder()
            for (ch in value.take(max)) {
                when {
                    ch == '\n' -> sb.append("\\n")
                    ch == '\r' -> sb.append("\\r")
                    ch == '\t' -> sb.append("\\t")
                    ch.code < 0x20 || ch.code == 0x7F ->
                        sb.append("\\u").append(ch.code.toString(16).padStart(4, '0'))
                    ch.isHighSurrogate() || ch.isLowSurrogate() ->
                        sb.append("\\u").append(ch.code.toString(16).padStart(4, '0'))
                    else -> sb.append(ch)
                }
            }
            if (value.length > max) sb.append("...(len=${value.length})")
            return sb.toString()
        }

        fun hasLoneSurrogate(value: String): Boolean {
            var i = 0
            while (i < value.length) {
                val c = value[i]
                if (c.isHighSurrogate()) {
                    if (i + 1 >= value.length || !value[i + 1].isLowSurrogate()) return true
                    i += 2
                } else if (c.isLowSurrogate()) {
                    return true
                } else {
                    i++
                }
            }
            return false
        }

        fun mutateString(rng: Random, base: String, noise: List<String>): String {
            val sb = StringBuilder(base)
            repeat(rng.nextInt(1, 5)) {
                val token = noise[rng.nextInt(noise.size)]
                when (rng.nextInt(3)) {
                    0 -> {
                        val pos = if (sb.isEmpty()) 0 else rng.nextInt(sb.length + 1)
                        sb.insert(pos, token)
                    }
                    1 -> sb.append(token)
                    else -> if (sb.isNotEmpty()) {
                        val start = rng.nextInt(sb.length)
                        val end = minOf(sb.length, start + rng.nextInt(1, 6))
                        sb.delete(start, end)
                    }
                }
            }
            return sb.toString()
        }

        fun isValidVerifierReference(value: String): Boolean {
            val allowed = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~"
            return value.length in 43..128 && value.all { it in allowed }
        }

        fun isPlausibleStateReference(value: String): Boolean {
            val allowed = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
            return value.length in 43..128 && value.all { it in allowed }
        }

        fun sha256Base64Url(value: String): String =
            Base64.getUrlEncoder().withoutPadding().encodeToString(
                MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.US_ASCII))
            )

        fun saturatingAdd(left: Long, right: Long): Long {
            val total = BigInteger.valueOf(left).add(BigInteger.valueOf(right))
            return if (total > BigInteger.valueOf(Long.MAX_VALUE)) Long.MAX_VALUE else total.toLong()
        }

        fun expectedExpiryMillis(now: Long, seconds: Long): Long {
            val total = BigInteger.valueOf(now).add(BigInteger.valueOf(seconds).multiply(BigInteger.valueOf(1000L)))
            return if (total > BigInteger.valueOf(Long.MAX_VALUE)) Long.MAX_VALUE else total.toLong()
        }

        fun pct(value: String): String =
            URLEncoder.encode(value, "UTF-8").replace("+", "%20")

        fun isValidTokenValueReference(value: String): Boolean =
            value.length in 1..8192 && value.all { it.code in 0x21..0x7E }

        fun isValidStateConnectorId(value: String): Boolean =
            value.length in 1..128 && Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,127}$").matches(value)

        fun isValidRedirectField(value: String): Boolean =
            value.length in 1..2048 && value.all { it.code in 0x21..0x7E }

        fun isValidScopeValue(value: String): Boolean =
            value.length in 1..512 && value.all { it.code in 0x21..0x7E }

        fun defaultConfigs(): Map<String, OAuthClientConfig> =
            ConnectorCatalog.all.associate { connector ->
                connector.id to OAuthClientConfig(
                    connectorId = connector.id,
                    clientId = "$SECRET_CLIENT_ID-${connector.id}",
                    brokerConfigured = connector.requiresBroker,
                )
            }

        fun newManager(
            transport: OAuthTokenTransport,
            store: OAuthTokenStore = InMemoryOAuthTokenStore(),
            clock: () -> Long = { FIXED_NOW },
            skew: Long = 60_000L,
            configs: Map<String, OAuthClientConfig> = defaultConfigs(),
        ): OAuthSessionManager = OAuthSessionManager(
            transport = transport,
            configs = configs,
            store = store,
            clock = clock,
            refreshSkewMillis = skew,
        )

        fun checkSnapshotInvariant(
            snapshot: OAuthSessionSnapshot,
            at: Long,
            v: Violations,
            context: String,
        ) {
            if (snapshot.connected != (snapshot.status == OAuthSessionStatus.CONNECTED)) {
                v.add("$context: connected flag inconsistent with status=${snapshot.status}")
            }
            when (snapshot.status) {
                OAuthSessionStatus.CONNECTED -> {
                    if (snapshot.expiresAtMillis != null && at >= snapshot.expiresAtMillis!!) {
                        v.add("$context: CONNECTED but expiresAtMillis=${snapshot.expiresAtMillis} <= now=$at")
                    }
                    if (snapshot.reason != null) {
                        v.add("$context: CONNECTED snapshot carries reason=${show(snapshot.reason)}")
                    }
                }
                OAuthSessionStatus.EXPIRED -> {
                    if (snapshot.reason == null) {
                        v.add("$context: EXPIRED snapshot has null reason")
                    }
                }
                OAuthSessionStatus.AUTHORIZATION_PENDING -> {
                    if (snapshot.pendingAuthorizationExpiresAtMillis == null) {
                        v.add("$context: AUTHORIZATION_PENDING missing pending expiry")
                    }
                }
                OAuthSessionStatus.DISCONNECTED -> {
                    if (snapshot.scopes.isNotEmpty() || snapshot.expiresAtMillis != null ||
                        snapshot.refreshable || snapshot.pendingAuthorizationExpiresAtMillis != null ||
                        snapshot.reason != null
                    ) {
                        v.add("$context: DISCONNECTED snapshot not empty: $snapshot")
                    }
                }
                else -> Unit
            }
        }
    }

    private fun Random.nextWeird(maxLen: Int): String {
        val target = if (maxLen <= 0) 0 else nextInt(0, maxLen + 1)
        val sb = StringBuilder()
        var guard = 0
        while (sb.length < target && guard++ < target + 8) {
            when (nextInt(16)) {
                0 -> sb.append(nextInt(0, 0x20).toChar())
                1 -> sb.append('\u0000')
                2 -> sb.append("😀")
                3 -> sb.append(if (nextBoolean()) '\uD83D' else '\uDE00')
                4 -> sb.append("\u202E")
                5 -> sb.append("\u3000")
                6, 7, 8 -> sb.append(NASTY_TOKENS[nextInt(NASTY_TOKENS.size)])
                9 -> sb.append('%')
                10 -> sb.append(nextInt(0x7F, 0x100).toChar())
                else -> sb.append(nextInt(0x20, 0x7F).toChar())
            }
        }
        return if (sb.length > maxLen) sb.substring(0, maxLen) else sb.toString()
    }

    private fun Random.nextToken(minLen: Int = 1, maxLen: Int = 60): String {
        val len = nextInt(minLen, maxLen + 1)
        return buildString(len) {
            repeat(len) { append(BASE64URL_ALPHABET[nextInt(BASE64URL_ALPHABET.length)]) }
        }
    }

    // =====================================================================
    // 1. OAuthPkce + constantTimeEquals + ConnectorCatalog
    // =====================================================================

    @Test
    fun oauthPkceConstantTimeCatalogAndClientIdFuzz() {
        val rng = Random(BASE_SEED + 1)
        val v = Violations("OAuthPkce/ConnectorCatalog")
        val secureRandom = SecureRandom(byteArrayOf(11, 22, 33, 44))

        // --- PKCE verifier / state syntax + S256 roundtrip (250 rounds) ---
        repeat(250) { round ->
            val candidate = when (round % 4) {
                0 -> rng.nextWeird(rng.nextInt(0, 150))
                1 -> buildString {
                    val len = rng.nextInt(0, 140)
                    repeat(len) { append(BASE64URL_ALPHABET[rng.nextInt(BASE64URL_ALPHABET.length)]) }
                }
                2 -> {
                    val base = buildString {
                        val len = rng.nextInt(40, 132)
                        repeat(len) { append(BASE64URL_ALPHABET[rng.nextInt(BASE64URL_ALPHABET.length)]) }
                    }
                    mutateString(rng, base, listOf(" ", "\n", "\u0000", "!", "~", ".", "%", "😀", "\uD83D"))
                }
                else -> {
                    // RFC 7636 allowed verifier chars only, valid length boundaries.
                    val allowed = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~"
                    val len = listOf(42, 43, 44, 128, 129).random(rng)
                    buildString { repeat(len) { append(allowed[rng.nextInt(allowed.length)]) } }
                }
            }

            val actualValid = try {
                OAuthPkce.isValidVerifier(candidate)
            } catch (t: Throwable) {
                v.add("isValidVerifier threw ${t::class.java.name} for ${show(candidate)}")
                false
            }
            val expectedValid = isValidVerifierReference(candidate)
            if (actualValid != expectedValid) {
                v.add("isValidVerifier mismatch expected=$expectedValid actual=$actualValid input=${show(candidate)}")
            }
            if (actualValid) {
                val challenge = try {
                    OAuthPkce.challengeS256(candidate)
                } catch (t: Throwable) {
                    v.add("challengeS256 threw ${t::class.java.name} for valid verifier ${show(candidate)}")
                    null
                }
                if (challenge != null && challenge != sha256Base64Url(candidate)) {
                    v.add("challengeS256 mismatch for verifier ${show(candidate)}")
                }
                if (challenge != null && !Regex("^[A-Za-z0-9_-]{43}$").matches(challenge)) {
                    v.add("challenge shape invalid: ${show(challenge)}")
                }
            } else {
                val err = runCatching { OAuthPkce.challengeS256(candidate) }.exceptionOrNull()
                if (err !is IllegalArgumentException) {
                    v.add("challengeS256 on invalid verifier should throw IllegalArgumentException, got $err for ${show(candidate)}")
                }
            }

            val plausible = try {
                OAuthPkce.isPlausibleState(candidate)
            } catch (t: Throwable) {
                v.add("isPlausibleState threw ${t::class.java.name} for ${show(candidate)}")
                false
            }
            if (plausible != isPlausibleStateReference(candidate)) {
                v.add("isPlausibleState mismatch expected=${isPlausibleStateReference(candidate)} actual=$plausible input=${show(candidate)}")
            }

            // constantTimeEquals reflexive + distinct invariant.
            val self = OAuthPkce.constantTimeEquals(candidate, candidate)
            if (!self) v.add("constantTimeEquals not reflexive for ${show(candidate)}")
            val other = rng.nextWeird(rng.nextInt(0, 80))
            if (candidate != other && OAuthPkce.constantTimeEquals(candidate, other)) {
                v.add("constantTimeEquals returned true for distinct strings a=${show(candidate)} b=${show(other)}")
            }
        }

        // Targeted: UTF-8 encoder replaces unpaired surrogates with '?' (0x3F), so
        // hashing toByteArray(UTF_8) makes distinct strings compare equal.
        val collisionPairs = listOf(
            "\uD800" to "?",
            "\uD83D" to "\uDE00",
            "a\uD800b" to "a?b",
            "\uDC00" to "?",
        )
        for ((a, b) in collisionPairs) {
            if (a != b && OAuthPkce.constantTimeEquals(a, b)) {
                v.add("constantTimeEquals collision: distinct ${show(a)} and ${show(b)} compare equal")
            }
        }

        // Generated PKCE/state stay in range and satisfy their own validators.
        repeat(30) {
            val pair = OAuthPkce.generatePkce(secureRandom)
            if (!OAuthPkce.isValidVerifier(pair.verifier)) v.add("generated verifier rejected: ${show(pair.verifier)}")
            if (pair.challenge != sha256Base64Url(pair.verifier)) v.add("generated challenge mismatch")
            if (pair.toString().contains(pair.verifier)) v.add("PkcePair.toString leaked verifier")
            val state = OAuthPkce.generateState(secureRandom)
            if (!OAuthPkce.isPlausibleState(state)) v.add("generated state rejected: ${show(state)}")
        }

        // --- ConnectorCatalog / OAuthConnector validation ---
        val invalidConnectors: List<Pair<String, () -> OAuthConnector>> = listOf(
            "id path traversal" to { ConnectorCatalog.linear.copy(id = "../slack") },
            "id uppercase" to { ConnectorCatalog.linear.copy(id = "Linear") },
            "id too short" to { ConnectorCatalog.linear.copy(id = "l") },
            "id too long" to { ConnectorCatalog.linear.copy(id = "a" + "b".repeat(41)) },
            "http auth endpoint" to { ConnectorCatalog.linear.copy(authorizationEndpoint = "http://linear.app/oauth/authorize") },
            "endpoint with userinfo" to { ConnectorCatalog.linear.copy(authorizationEndpoint = java.net.URI("https", "user:pass", "linear.app", -1, "/oauth/authorize", null, null).toASCIIString()) },
            "endpoint with query" to { ConnectorCatalog.linear.copy(authorizationEndpoint = "https://linear.app/oauth/authorize?x=1") },
            "endpoint with fragment" to { ConnectorCatalog.linear.copy(authorizationEndpoint = "https://linear.app/oauth/authorize#f") },
            "endpoint missing host" to { ConnectorCatalog.linear.copy(authorizationEndpoint = "https:///oauth") },
            "endpoint with NUL" to { ConnectorCatalog.linear.copy(tokenEndpoint = "https://linear.app/oauth/token\u0000") },
            "extra reserved key" to {
                ConnectorCatalog.linear.copy(extraAuthorizationParameters = mapOf("state" to "forged"))
            },
            "extra too many" to {
                ConnectorCatalog.linear.copy(
                    extraAuthorizationParameters = (1..9).associate { "p$it" to "v" }
                )
            },
            "extra control value" to {
                ConnectorCatalog.linear.copy(extraAuthorizationParameters = mapOf("p" to "bad\u0000value"))
            },
            "scope with whitespace" to {
                ConnectorCatalog.linear.copy(
                    readOnlyActions = listOf(
                        ConnectorAction("read-workspace", "Read", ConnectorActionAccess.READ_ONLY, listOf("bad scope"))
                    ),
                    approvalActions = emptyList(),
                )
            },
            "scope with comma when comma-separated" to {
                ConnectorCatalog.linear.copy(
                    readOnlyActions = listOf(
                        ConnectorAction("read-workspace", "Read", ConnectorActionAccess.READ_ONLY, listOf("a,b"))
                    ),
                    approvalActions = emptyList(),
                )
            },
            "duplicate action ids" to {
                ConnectorCatalog.linear.copy(
                    approvalActions = listOf(
                        ConnectorAction("read-workspace", "Dup", ConnectorActionAccess.REQUIRES_APPROVAL, listOf("w"))
                    )
                )
            },
            "approval access wrong" to {
                ConnectorCatalog.linear.copy(
                    readOnlyActions = listOf(
                        ConnectorAction("read-workspace", "Read", ConnectorActionAccess.REQUIRES_APPROVAL, listOf("read"))
                    )
                )
            },
            "approval scope overlaps read-only" to {
                ConnectorCatalog.linear.copy(
                    approvalActions = listOf(
                        ConnectorAction("write-x", "Write", ConnectorActionAccess.REQUIRES_APPROVAL, listOf("read"))
                    )
                )
            },
            "empty read-only actions" to { ConnectorCatalog.linear.copy(readOnlyActions = emptyList()) },
            "scope with control char" to {
                ConnectorCatalog.linear.copy(
                    readOnlyActions = listOf(
                        ConnectorAction("read-workspace", "Read", ConnectorActionAccess.READ_ONLY, listOf("read\u0000x"))
                    ),
                    approvalActions = emptyList(),
                )
            },
        )
        for ((label, factory) in invalidConnectors) {
            val err = try {
                factory()
                null
            } catch (t: Throwable) {
                t
            }
            if (err == null) {
                v.add("OAuthConnector accepted invalid case: $label")
            } else if (err !is IllegalArgumentException) {
                v.add("OAuthConnector invalid case $label threw ${err::class.java.name}: ${err.message}")
            }
        }

        val validCopy = try {
            ConnectorCatalog.linear.copy(id = "fuzz-connector")
        } catch (t: Throwable) {
            v.add("valid OAuthConnector copy rejected: ${t::class.java.name}: ${t.message}")
            null
        }
        if (validCopy != null) {
            if (validCopy.supportsPkce != (validCopy.pkceSupport == io.sunaro.app.core.connectors.oauth.PkceSupport.S256)) {
                v.add("supportsPkce inconsistent")
            }
            if (validCopy.effectiveRefreshEndpoint != (validCopy.refreshEndpoint ?: validCopy.tokenEndpoint)) {
                v.add("effectiveRefreshEndpoint inconsistent")
            }
            if (validCopy.actions != validCopy.readOnlyActions + validCopy.approvalActions) {
                v.add("actions != readOnly + approval")
            }
        }

        for (connector in ConnectorCatalog.all) {
            if (ConnectorCatalog.find(connector.id) !== connector) {
                v.add("ConnectorCatalog.find did not return $connector.id")
            }
            if (connector.authorizationScopes() != connector.readOnlyScopes) {
                v.add("${connector.id}: default authorizationScopes != readOnlyScopes")
            }
            val allApproval = connector.approvalActions.map { it.id }.toSet()
            val allScopes = connector.authorizationScopes(allApproval)
            if (!allScopes.containsAll(connector.readOnlyScopes) || !allScopes.containsAll(connector.approvalScopes)) {
                v.add("${connector.id}: approved scopes missing required scopes")
            }
            val unknown = runCatching { connector.authorizationScopes(setOf("unknown-action-id")) }.exceptionOrNull()
            if (unknown !is IllegalArgumentException) {
                v.add("${connector.id}: unknown approval id should throw IllegalArgumentException, got $unknown")
            }
            for (badClient in listOf(null, "", "   ", "short", "client_id", "your_client_id", "changeme", "test", "placeholder")) {
                val setup = ConnectorCatalog.setup(connector, badClient, brokerConfigured = true)
                if (setup.state != ConnectorSetupState.NEEDS_CONFIGURATION || setup.canBeginAuthorization) {
                    v.add("${connector.id}: bad clientId ${show(badClient)} yielded ${setup.state}")
                }
                if (setup.onboarding.steps.isEmpty() || setup.onboarding.callbackUriExample != ConnectorCatalog.defaultRedirect(connector.id)) {
                    v.add("${connector.id}: onboarding malformed")
                }
            }
            val readyNoBroker = ConnectorCatalog.setup(connector, SECRET_CLIENT_ID, brokerConfigured = false)
            val expectedNoBroker = when {
                !connector.supportsPkce -> ConnectorSetupState.NEEDS_BROKER
                connector.requiresBroker -> ConnectorSetupState.NEEDS_BROKER
                else -> ConnectorSetupState.READY
            }
            if (readyNoBroker.state != expectedNoBroker ||
                readyNoBroker.canBeginAuthorization != (expectedNoBroker == ConnectorSetupState.READY)
            ) {
                v.add("${connector.id}: setup(broker=false) expected $expectedNoBroker got ${readyNoBroker.state}")
            }
            val readyBroker = ConnectorCatalog.setup(connector, SECRET_CLIENT_ID, brokerConfigured = true)
            val expectedBroker = if (connector.id in setOf("wechat-open", "wecom"))
                ConnectorSetupState.NEEDS_BROKER else ConnectorSetupState.READY
            if (readyBroker.state != expectedBroker) {
                v.add("${connector.id}: setup(broker=true) expected $expectedBroker got ${readyBroker.state}")
            }
        }

        // --- isUsableClientId fuzz (200 rounds) ---
        repeat(200) { round ->
            val input = when (round % 4) {
                0 -> null
                1 -> rng.nextWeird(rng.nextInt(0, 80))
                2 -> "  " + (if (rng.nextBoolean()) SECRET_CLIENT_ID else rng.nextWeird(20)) + "  "
                else -> {
                    val len = rng.nextInt(0, 530)
                    buildString { repeat(len) { append(rng.nextInt(0x20, 0x7F).toChar()) } }
                }
            }
            val usable = try {
                ConnectorCatalog.isUsableClientId(input)
            } catch (t: Throwable) {
                v.add("isUsableClientId threw ${t::class.java.name} for ${show(input)}")
                false
            }
            if (usable) {
                val trimmed = input?.trim()
                if (trimmed == null || trimmed.length !in 6..512 || trimmed.any { it.code !in 0x21..0x7E }) {
                    v.add("isUsableClientId accepted malformed input ${show(input)}")
                }
            }
            if (input != null) {
                val wrapped = ConnectorCatalog.isUsableClientId("  $input  ")
                if (wrapped != usable) {
                    v.add("isUsableClientId not trim-idempotent input=${show(input)} usable=$usable wrapped=$wrapped")
                }
            }
        }

        v.assertClean()
    }

    // =====================================================================
    // 2. OAuthStateStore lifecycle / expiry / single-use fuzz
    // =====================================================================

    @Test
    fun oauthStateStoreExpiryConsumeAndLifecycleFuzz() {
        val rng = Random(BASE_SEED + 2)
        val v = Violations("OAuthStateStore")
        val secureRandom = SecureRandom(byteArrayOf(7, 17, 27, 37))

        // Targeted: overflow in expiry check for negative `now`.
        for ((now, ttl) in listOf(-1L to 60_000L, Long.MIN_VALUE to 1_000L, -60_000L to 600_000L)) {
            val issued = try {
                OAuthStateStore().issue(ConnectorCatalog.SLACK, VALID_REDIRECT, listOf("channels:read"), now, ttl, secureRandom)
            } catch (t: Throwable) {
                v.add("issue threw ${t::class.java.name} at now=$now ttl=$ttl: ${t.message}")
                null
            }
            if (issued != null) {
                val expected = saturatingAdd(now, ttl)
                if (issued.expiresAtMillis != expected) {
                    v.add(
                        "issue expiresAtMillis overflow at now=$now ttl=$ttl: expected=$expected " +
                            "actual=${issued.expiresAtMillis} (expiry clamped to Long.MAX_VALUE)"
                    )
                }
            }
        }

        // Fuzz accepted/rejected arguments and consume semantics (250 rounds).
        repeat(250) { round ->
            val maxPending = rng.nextInt(1, 9)
            val store = try {
                OAuthStateStore(maxPending)
            } catch (t: Throwable) {
                v.add("OAuthStateStore($maxPending) threw ${t::class.java.name}")
                return@repeat
            }
            val now = when (rng.nextInt(10)) {
                0 -> Long.MIN_VALUE
                1 -> -1L
                2 -> 0L
                3 -> Long.MAX_VALUE
                4 -> Long.MAX_VALUE - rng.nextLong(0, 1000)
                5 -> -rng.nextLong(1, 1_000_000)
                else -> rng.nextLong(1, 4_000_000_000_000L)
            }
            val ttl = if (rng.nextInt(9) == 0) rng.nextLong(-10, 11) else rng.nextLong(1, 1_000_000)
            val connectorId = rng.nextWeird(rng.nextInt(0, 40))
            val redirect = rng.nextWeird(rng.nextInt(0, 60))
            val scopes = List(rng.nextInt(0, 4)) { rng.nextWeird(30) }
            val expectedReject = !isValidStateConnectorId(connectorId) ||
                !isValidRedirectField(redirect) ||
                scopes.isEmpty() || scopes.any { !isValidScopeValue(it) } || ttl <= 0

            val result = runCatching { store.issue(connectorId, redirect, scopes, now, ttl, secureRandom) }
            val err = result.exceptionOrNull()
            val item = result.getOrNull()
            if (expectedReject) {
                if (err == null) {
                    v.add("issue accepted invalid args connector=${show(connectorId)} redirect=${show(redirect)} scopes=${scopes.size} ttl=$ttl")
                } else if (err !is IllegalArgumentException) {
                    v.add("issue invalid args threw ${err::class.java.name}: ${err.message}")
                }
                return@repeat
            }
            if (item == null) {
                v.add("issue failed unexpectedly: ${err?.let { "${it::class.java.name}: ${it.message}" }}")
                return@repeat
            }
            if (!OAuthPkce.isPlausibleState(item.state)) v.add("issued state implausible: ${show(item.state)}")
            if (!OAuthPkce.isValidVerifier(item.codeVerifier)) v.add("issued verifier invalid: ${show(item.codeVerifier)}")
            if (item.codeChallenge != OAuthPkce.challengeS256(item.codeVerifier)) {
                v.add("issued challenge/verifier mismatch")
            }
            if (item.connectorId != connectorId || item.redirectUri != redirect ||
                item.scopes != scopes || item.createdAtMillis != now
            ) {
                v.add("issued authorization fields altered (round $round)")
            }
            val expectedExpiry = saturatingAdd(now, ttl)
            if (item.expiresAtMillis != expectedExpiry) {
                v.add(
                    "issue expiresAtMillis incorrect at now=$now ttl=$ttl: expected=$expectedExpiry " +
                        "actual=${item.expiresAtMillis}"
                )
            }
            if (item.toString().contains(item.codeVerifier)) {
                v.add("PendingOAuthAuthorization.toString leaked code verifier")
            }

            // pendingFor must agree with the item's actual expiry boundary.
            if (now < item.expiresAtMillis) {
                val pending = store.pendingFor(connectorId, now)
                if (pending == null || pending.state != item.state) {
                    v.add("pendingFor missing active authorization at now=$now expiry=${item.expiresAtMillis} round=$round")
                }
            }

            val consumed = store.consume(item.state, now)
            if (now < item.expiresAtMillis) {
                if (consumed !is OAuthStateStore.ConsumeResult.Accepted) {
                    v.add("consume expected Accepted at now=$now expiry=${item.expiresAtMillis}, got $consumed")
                } else if (consumed.authorization.state != item.state ||
                    consumed.authorization.codeVerifier != item.codeVerifier
                ) {
                    v.add("consume returned altered authorization")
                }
            } else {
                if (consumed !is OAuthStateStore.ConsumeResult.Expired) {
                    v.add("consume expected Expired at now=$now expiry=${item.expiresAtMillis}, got $consumed")
                }
            }
            val pendingAfter = store.pendingFor(connectorId, now)
            if (pendingAfter != null) {
                v.add("pendingFor returned consumed/expired authorization at now=$now")
            }
            val replay = store.consume(item.state, now)
            if (replay != OAuthStateStore.ConsumeResult.Unknown) {
                v.add("replayed state not Unknown: $replay")
            }
        }

        // Capacity + supersede semantics.
        val capStore = OAuthStateStore(maxPending = 3)
        val issuedList = (0 until 4).map { i ->
            capStore.issue("conn-$i", VALID_REDIRECT, listOf("read"), 100L + i * 100L, 10_000L, secureRandom)
        }
        if (capStore.size(1_000L) != 3) v.add("maxPending capacity not enforced: size=${capStore.size(1_000L)}")
        if (capStore.pendingFor("conn-0", 1_000L) != null) v.add("oldest pending entry was not evicted")
        if (capStore.pendingFor("conn-3", 1_000L) == null) v.add("newest pending entry missing")

        val superStore = OAuthStateStore(maxPending = 8)
        val first = superStore.issue(ConnectorCatalog.SLACK, VALID_REDIRECT, listOf("a"), 1_000L, 60_000L, secureRandom)
        val second = superStore.issue(ConnectorCatalog.SLACK, VALID_REDIRECT, listOf("b"), 2_000L, 60_000L, secureRandom)
        if (first.state == second.state) v.add("superseding issue reused state")
        if (superStore.consume(first.state, 2_001L) != OAuthStateStore.ConsumeResult.Unknown) {
            v.add("superseded state was not invalidated")
        }
        if (superStore.pendingFor(ConnectorCatalog.SLACK, 2_001L)?.state != second.state) {
            v.add("pendingFor did not return superseding state")
        }
        if (superStore.discardConnector(ConnectorCatalog.SLACK) != 1) {
            v.add("discardConnector count wrong")
        }

        assertEquals("OAuthStateStore constructor bounds", true, runCatching { OAuthStateStore(0) }.exceptionOrNull() is IllegalArgumentException)
        assertEquals("OAuthStateStore constructor bounds", true, runCatching { OAuthStateStore(1025) }.exceptionOrNull() is IllegalArgumentException)

        v.assertClean()
    }

    // =====================================================================
    // 3. OAuthSessionManager callback parsing + URL building fuzz
    // =====================================================================

    private fun randomCallbackUri(rng: Random): String {
        val bases = listOf(
            "sunaro://oauth/callback", "SUNARO://oauth/callback",
            "https://app.sunaro.test/oauth/callback", "http://127.0.0.1:8080/cb",
            "http://localhost:53682/callback", "sunaro://oauth/callback/extra",
            "relative/path", "://", "", "sunaro://oauth/callback?",
        )
        val extraParams = listOf(
            "state", "code", "error", "error_description", "%73tate", "STATE", "", "a",
            "state=x&state=y", "code=a&code=b", "error=e&error=e",
            "code=a&error=access_denied", "error_description=bad%00text",
        )
        return when (rng.nextInt(5)) {
            0 -> {
                val base = bases[rng.nextInt(bases.size)]
                val parts = ArrayList<String>()
                repeat(rng.nextInt(0, 5)) {
                    val name = extraParams[rng.nextInt(extraParams.size)]
                    val value = when (rng.nextInt(5)) {
                        0 -> pct(rng.nextWeird(50))
                        1 -> rng.nextWeird(50)
                        2 -> listOf("%00", "%2", "%ZZ", "%E0%A4%A", "%C0%AF", "%F0%9F%98%80", "+", "a+b")
                            .let { it[rng.nextInt(it.size)] }
                        3 -> pct(rng.nextToken(40, 60))
                        else -> ""
                    }
                    parts += if (rng.nextInt(6) == 0) name else "$name=$value"
                }
                base + "?" + parts.joinToString("&")
            }
            1 -> "sunaro://oauth/callback?state=${pct(rng.nextWeird(60))}&code=abc" +
                if (rng.nextBoolean()) "#frag" else ""
            2 -> {
                val base = listOf("sunaro://oauth/callback", "https://app.sunaro.test/oauth/callback")[rng.nextInt(2)]
                val fixed = listOf(
                    "state=x&state=y", "state=%41&code=a", "error=bad%ZZ",
                    "state=", "&&", "state=a&", "&state=a", "st%61te=abc", "state=%00",
                    "=x", "state=a=b&code=c", "code=ok",
                )[rng.nextInt(12)]
                base + "?" + fixed
            }
            3 -> mutateString(
                rng,
                "sunaro://oauth/callback?state=${pct(rng.nextToken(43, 60))}&code=abc",
                listOf("\u0000", " ", "\t", "\n", "%", "&", "=", "#", "😀", "\uD800", "\u202E", "\u3000", "?"),
            )
            else -> if (rng.nextInt(50) == 0) {
                "sunaro://oauth/callback?state=" + "a".repeat(9000)
            } else {
                "https://app.sunaro.test/oauth/callback?error=access_denied&state=${pct(rng.nextToken(43, 43))}"
            }
        }
    }

    private fun randomRedirectCandidate(rng: Random): String {
        val list = listOf(
            VALID_REDIRECT, HTTPS_REDIRECT, "http://127.0.0.1:8080/cb",
            "http://localhost:53682/callback", "http://[::1]:8080/cb", "sunaro://oauth",
            "", " ", "sunaro://", "sunaro:///cb", "sunaro:oauth/cb", "http://example.com/cb",
            "http://127.0.0.1/cb", "http://localhost/cb", "sunaro://oauth:8080/cb",
            "https://app.sunaro.test/cb?x=1", "https://app.sunaro.test/cb#frag",
            java.net.URI("https", "user:pass", "app.sunaro.test", -1, "/cb", null, null).toASCIIString(), "ftp://app.sunaro.test/cb",
            "https://app.sunaro.test/" + "a".repeat(2100), "https://app.sunaro.test/cb\n",
            "sunaro://oauth/callback/../x", "sunaro://oauth/callback%2F..",
        )
        return if (rng.nextInt(4) == 0) {
            mutateString(rng, list[rng.nextInt(list.size)], listOf("\u0000", " ", "\n", "%", "#", "?", "😀"))
        } else {
            list[rng.nextInt(list.size)]
        }
    }

    private fun validateAuthorizationRequest(
        connector: OAuthConnector,
        req: OAuthAuthorizationRequest,
        clientId: String,
        approved: Set<String>,
        expectedNow: Long,
        expectedTtl: Long,
        v: Violations,
    ) {
        val expectedScopes = if (connector.id == "dingtalk") listOf("openid", "corpid")
            else runCatching { connector.authorizationScopes(approved) }.getOrNull() ?: return
        val url = req.authorizationUrl
        val endpointPrefix = connector.authorizationEndpoint + "?"
        if (!url.startsWith(endpointPrefix)) {
            v.add("${connector.id}: auth URL does not start with endpoint+?: ${show(url)}")
            return
        }
        var queryAndFragment = url.substring(endpointPrefix.length)
        val fragment = connector.authorizationFragment
        if (fragment != null) {
            if (!queryAndFragment.endsWith("#$fragment")) {
                v.add("${connector.id}: auth URL missing fragment #$fragment: ${show(url)}")
            }
            queryAndFragment = queryAndFragment.removeSuffix("#$fragment")
        } else if ('#' in queryAndFragment) {
            v.add("${connector.id}: unexpected fragment in auth URL")
        }
        val pairs = ArrayList<Pair<String, String>>()
        for (part in queryAndFragment.split('&')) {
            val idx = part.indexOf('=')
            if (idx <= 0) {
                v.add("${connector.id}: malformed auth query part ${show(part)}")
                continue
            }
            val key = try {
                URLDecoder.decode(part.substring(0, idx), "UTF-8")
            } catch (_: Exception) {
                ""
            }
            val value = try {
                URLDecoder.decode(part.substring(idx + 1), "UTF-8")
            } catch (_: Exception) {
                ""
            }
            pairs += key to value
        }
        val map = pairs.toMap()
        if (pairs.size != map.size) v.add("${connector.id}: duplicate query key in auth URL")
        fun expect(key: String, expected: String) {
            val actual = map[key]
            if (actual != expected) {
                v.add("${connector.id}: auth param $key expected=${show(expected)} actual=${show(actual)}")
            }
        }
        expect("response_type", "code")
        expect(connector.clientIdParameterName, clientId)
        expect("redirect_uri", req.redirectUri)
        expect("state", req.state)
        if (connector.supportsPkce) {
            expect("code_challenge_method", "S256")
            val challenge = map["code_challenge"]
            if (challenge == null || !Regex("^[A-Za-z0-9_-]{43}$").matches(challenge)) {
                v.add("${connector.id}: invalid code_challenge ${show(challenge)}")
            }
        } else if ("code_challenge" in map || "code_challenge_method" in map) {
            v.add("unsupported PKCE parameters")
        }
        val scopeParam = connector.scopeParameterName
        if (scopeParam != null && expectedScopes.isNotEmpty()) {
            expect(scopeParam, expectedScopes.joinToString(connector.scopeSeparator))
        }
        if (scopeParam != null && expectedScopes.isEmpty() && scopeParam in map) {
            v.add("${connector.id}: unexpected empty-scope parameter")
        }
        for ((key, value) in connector.extraAuthorizationParameters) {
            expect(key, value)
        }
        if ("code_verifier" in map) v.add("${connector.id}: code_verifier leaked into authorization URL")
        if (req.scopes != expectedScopes) {
            v.add("${connector.id}: request scopes ${req.scopes} != expected $expectedScopes")
        }
        if (!OAuthPkce.isPlausibleState(req.state)) v.add("${connector.id}: request state implausible")
        if (req.connectorId != connector.id) v.add("${connector.id}: request connectorId mismatch")
        val expectedExpiry = saturatingAdd(expectedNow, expectedTtl)
        if (req.expiresAtMillis != expectedExpiry) {
            v.add("${connector.id}: authorization expiresAtMillis expected=$expectedExpiry actual=${req.expiresAtMillis}")
        }
    }

    @Test
    fun oauthSessionManagerCallbackAndAuthorizationUrlFuzz() {
        val rng = Random(BASE_SEED + 3)
        val v = Violations("OAuthSessionManager callback/url")
        val transport = FakeTransport()
        val configs = defaultConfigs()
        val manager = OAuthSessionManager(transport, configs, InMemoryOAuthTokenStore(), { FIXED_NOW })
        val connectors = ConnectorCatalog.all

        // Targeted redirect URI validation checks on a READY connector.
        val slackManager = OAuthSessionManager(FakeTransport(), configs, InMemoryOAuthTokenStore(), { FIXED_NOW })
        val invalidRedirects = listOf(
            "", " ", "sunaro://", "sunaro:///cb", "sunaro:oauth/cb", "http://example.com/cb",
            "http://127.0.0.1/cb", "http://localhost/cb", "sunaro://oauth:8080/cb",
            "https://app.sunaro.test/cb?x=1", "https://app.sunaro.test/cb#frag",
            java.net.URI("https", "user:pass", "app.sunaro.test", -1, "/cb", null, null).toASCIIString(), "ftp://app.sunaro.test/cb",
            "https://app.sunaro.test/" + "a".repeat(2049), "https://app.sunaro.test/cb\n",
            "https://app.sunaro.test/cb\u0000", "javascript:alert(1)",
        )
        for (redirect in invalidRedirects) {
            val err = runCatching {
                slackManager.beginAuthorization(ConnectorCatalog.SLACK, redirect)
            }.exceptionOrNull()
            if (err !is IllegalArgumentException) {
                v.add("invalid redirect_uri ${show(redirect)} should throw IllegalArgumentException, got $err")
            }
        }
        val unknownApproval = runCatching {
            slackManager.beginAuthorization(ConnectorCatalog.SLACK, VALID_REDIRECT, setOf("post-message", "read-channels"))
        }.exceptionOrNull()
        if (unknownApproval !is IllegalArgumentException) {
            v.add("unknown/non-approval action id should throw IllegalArgumentException, got $unknownApproval")
        }

        repeat(300) { round ->
            when (round % 3) {
                0 -> {
                    // Arbitrary/malformed callback URI.
                    val raw = randomCallbackUri(rng)
                    val res = runCatching { manager.handleCallback(raw) }
                    val err = res.exceptionOrNull()
                    if (err != null) {
                        if (err !is OAuthException.CallbackRejected) {
                            v.add("handleCallback threw ${err::class.java.name} for ${show(raw)}: ${err.message}")
                        }
                    } else {
                        when (val parsed = res.getOrThrow()) {
                            is OAuthCallbackResult.Code -> {
                                if (parsed.code.length !in 1..4096 || parsed.code.any { it.code !in 0x21..0x7E }) {
                                    v.add("accepted invalid code ${show(parsed.code)}")
                                }
                                if (!OAuthPkce.isValidVerifier(parsed.verifier)) {
                                    v.add("accepted callback carried invalid verifier")
                                }
                            }
                            is OAuthCallbackResult.Denied -> {
                                if (!Regex("^[a-z][a-z0-9_]{0,63}$").matches(parsed.error)) {
                                    v.add("Denied carries invalid error ${show(parsed.error)}")
                                }
                                val desc = parsed.description
                                if (desc != null && (desc.length > 512 || desc.any { it.isISOControl() })) {
                                    v.add("Denied description not sanitized/limited: ${show(desc)}")
                                }
                            }
                        }
                    }
                }
                1 -> {
                    // Valid beginAuthorization -> URL invariants -> callback roundtrip.
                    val connector = connectors[rng.nextInt(connectors.size)]
                    val approved = when (rng.nextInt(5)) {
                        0 -> emptySet()
                        1 -> connector.approvalActions.map { it.id }.toSet()
                        2 -> setOf("unknown-action")
                        3 -> connector.readOnlyActions.take(1).map { it.id }.toSet()
                        else -> connector.approvalActions.take(1).map { it.id }.toSet()
                    }
                    val redirect = randomRedirectCandidate(rng)
                    val res = runCatching { manager.beginAuthorization(connector.id, redirect, approved) }
                    val err = res.exceptionOrNull()
                    if (err != null) {
                        if (err !is IllegalArgumentException) {
                            v.add("beginAuthorization threw ${err::class.java.name} for ${connector.id}/${show(redirect)}: ${err.message}")
                        } else {
                            val setup = manager.setup(connector.id)
                            if (setup.state == ConnectorSetupState.READY && redirect in listOf(
                                    VALID_REDIRECT, HTTPS_REDIRECT, "http://127.0.0.1:8080/cb",
                                    "http://localhost:53682/callback", "http://[::1]:8080/cb", "sunaro://oauth",
                                ) && runCatching { connector.authorizationScopes(approved) }.isSuccess
                            ) {
                                v.add("valid beginAuthorization rejected: ${connector.id} redirect=${show(redirect)} approved=$approved err=${err.message}")
                            }
                        }
                    } else {
                        when (val start = res.getOrThrow()) {
                            is OAuthStart.NeedsSetup -> {
                                if (connector.supportsPkce) {
                                    v.add("${connector.id}: Ready PKCE connector returned NeedsSetup state=${start.setup.state}")
                                }
                            }
                            is OAuthStart.Ready -> {
                                if (!connector.supportsPkce && connector.id !in setOf("dingtalk", "notion")) v.add("${connector.id}: non-PKCE connector returned Ready")
                                val req = start.request
                                val clientId = configs.getValue(connector.id).clientId!!.trim()
                                validateAuthorizationRequest(connector, req, clientId, approved, FIXED_NOW, DEFAULT_TTL, v)

                                val mode = rng.nextInt(5)
                                val callbackQuery = when (mode) {
                                    0 -> "state=${pct(req.state)}&code=${pct(rng.nextWeird(40))}"
                                    1 -> "state=${pct(req.state)}&error=${pct(
                                        listOf("access_denied", "invalid_request", "Bad", "", "a\u0000b")[rng.nextInt(5)]
                                    )}&error_description=${pct(rng.nextWeird(80))}"
                                    2 -> "state=${pct(req.state)}"
                                    3 -> "state=${pct(req.state)}&code=ok&error=access_denied"
                                    else -> "state=${pct(req.state)}&code=${pct("code-" + rng.nextInt(100000))}"
                                }
                                val callbackUri = req.redirectUri + "?" + callbackQuery
                                val cbRes = runCatching { manager.handleCallback(callbackUri) }
                                val cbErr = cbRes.exceptionOrNull()
                                if (cbErr != null) {
                                    if (cbErr !is OAuthException.CallbackRejected) {
                                        v.add("handleCallback(flow) threw ${cbErr::class.java.name}: ${cbErr.message}")
                                    } else {
                                        when (mode) {
                                            2 -> if (cbErr.reason != CallbackRejectionReason.MISSING_CODE) {
                                                v.add("mode2 expected MISSING_CODE got ${cbErr.reason}")
                                            }
                                            3 -> if (cbErr.reason != CallbackRejectionReason.CONFLICTING_RESPONSE) {
                                                v.add("mode3 expected CONFLICTING_RESPONSE got ${cbErr.reason}")
                                            }
                                        }
                                    }
                                } else if (mode == 4) {
                                    when (val out = cbRes.getOrThrow()) {
                                        is OAuthCallbackResult.Code -> {
                                            if (out.connectorId != connector.id) v.add("callback connectorId mismatch")
                                            if (out.redirectUri != req.redirectUri || out.redirectUri != req.redirectUri) {
                                                v.add("callback redirectUri mismatch")
                                            }
                                            if (out.scopes != req.scopes) v.add("callback scopes mismatch")
                                            val query = req.authorizationUrl.substringAfter('?').substringBefore('#')
                                            val challenge = query.split('&')
                                                .firstOrNull { it.startsWith("code_challenge=") }
                                                ?.substringAfter('=')
                                                ?.let { URLDecoder.decode(it, "UTF-8") }
                                            if (challenge == null || OAuthPkce.challengeS256(out.verifier) != challenge) {
                                                v.add("authorization code_challenge does not match callback verifier")
                                            }
                                        }
                                        is OAuthCallbackResult.Denied -> v.add("mode4 expected Code got Denied")
                                    }
                                } else if (mode == 0) {
                                    when (val out = cbRes.getOrThrow()) {
                                        is OAuthCallbackResult.Code -> {
                                            if (out.connectorId != connector.id) v.add("random-code connectorId mismatch")
                                        }
                                        is OAuthCallbackResult.Denied -> v.add("mode0 weird code should not deny")
                                    }
                                } else if (mode == 1 && cbRes.getOrThrow() is OAuthCallbackResult.Denied) {
                                    val denied = cbRes.getOrThrow() as OAuthCallbackResult.Denied
                                    if (!Regex("^[a-z][a-z0-9_]{0,63}$").matches(denied.error)) {
                                        v.add("Denied invalid error ${show(denied.error)}")
                                    }
                                }
                                // State is single-use even for conflicting/invalid callbacks.
                                val replayErr = runCatching { manager.handleCallback(callbackUri) }.exceptionOrNull()
                                if (replayErr !is OAuthException.CallbackRejected) {
                                    v.add("replayed callback not rejected: $replayErr")
                                } else if (replayErr.reason != CallbackRejectionReason.INVALID_STATE) {
                                    // Expired is acceptable only if clock crossed expiry (fixed clock here, so not expected).
                                    v.add("replayed callback reason expected INVALID_STATE, got ${replayErr.reason}")
                                }
                            }
                        }
                    }
                }
                else -> {
                    val raw = randomCallbackUri(rng)
                    val res = runCatching { manager.handleCallback(raw) }
                    val err = res.exceptionOrNull()
                    if (err != null && err !is OAuthException.CallbackRejected) {
                        v.add("handleCallback(structured) threw ${err::class.java.name} for ${show(raw)}: ${err.message}")
                    }
                }
            }
        }

        // Sanity: all catalog connectors are resolvable and unknown lookup rejects cleanly.
        assertNull(ConnectorCatalog.find("unknown-connector"))
        assertTrue(runCatching { ConnectorCatalog.require("unknown-connector") }.exceptionOrNull() is IllegalArgumentException)
        v.assertClean()
    }

    // =====================================================================
    // 4. Token grant validation / clock overflow / expiry fuzz
    // =====================================================================

    @Test
    fun oauthSessionManagerTokenGrantClockAndExpiryFuzz() = runTest {
        val rng = Random(BASE_SEED + 4)
        val v = Violations("OAuthSessionManager token grant")
        val store = InMemoryOAuthTokenStore()
        val transport = FakeTransport()
        var clockValue = 0L
        val manager = OAuthSessionManager(
            transport = transport,
            configs = defaultConfigs(),
            store = store,
            clock = { clockValue },
            refreshSkewMillis = 60_000L,
        )
        val secureRandom = SecureRandom(byteArrayOf(5, 6, 7, 8))

        val clockPool = listOf(
            0L, 1L, -1L, -60_000L, Long.MIN_VALUE, Long.MAX_VALUE,
            Long.MAX_VALUE - 1000L, FIXED_NOW, -FIXED_NOW,
        )
        val accessPool = listOf(
            "access-token-1", "tok", "a".repeat(100), "", " ", "bad token", "bad\u0000token",
            "😀token", "x".repeat(9000), "\r\n", "Bearer", "?", "~",
        )
        val refreshPool = listOf(
            "refresh-token-1", "rt", "", " ", "bad refresh", "r\u0000t", "😀", "x".repeat(9000), "?",
        )
        val tokenTypePool = listOf(
            "Bearer", "bearer", " BEARER ", "Basic", "", "   ", "bot", "user",
            "Bearer\u0000", "Bearer extra", "Token", "bearer\t",
        )
        val expiryPool = listOf(
            null, -1L, 0L, 1L, 3600L, 366L * 24 * 3600, 366L * 24 * 3600 + 1L,
            Long.MAX_VALUE, Long.MIN_VALUE, 86400L, 60L, 86_400L,
        )
        val refreshExpiryPool = listOf(
            null, -1L, 0L, 1L, 86400L, 10L * 366 * 24 * 3600, 10L * 366 * 24 * 3600 + 1L,
            Long.MAX_VALUE, Long.MIN_VALUE, 300L,
        )
        val responseScopePool: List<Set<String>?> = listOf(
            null, emptySet(), setOf("read"), setOf("channels:read", "users:read"),
            setOf("  "), setOf("read", "  "), setOf("read\u0000evil"),
            setOf("😀"), setOf("a b"), setOf("x".repeat(513)), setOf("ok"),
        )
        val requestedScopePool = listOf(
            "read", "channels:read", "https://www.googleapis.com/auth/gmail.readonly", "users:read",
        )
        val maxTokenLife = 366L * 24 * 3600
        val maxRefreshLife = 10L * 366 * 24 * 3600

        repeat(300) { round ->
            clockValue = if (rng.nextInt(3) == 0) {
                clockPool[rng.nextInt(clockPool.size)]
            } else {
                rng.nextLong()
            }
            val connector = listOf(ConnectorCatalog.slack, ConnectorCatalog.linear, ConnectorCatalog.gmail)[rng.nextInt(3)]
            val requestedScopes = List(rng.nextInt(1, 4)) {
                requestedScopePool[rng.nextInt(requestedScopePool.size)]
            }.toSet()
            val response = OAuthTokenResponse(
                accessToken = accessPool[rng.nextInt(accessPool.size)],
                tokenType = tokenTypePool[rng.nextInt(tokenTypePool.size)],
                refreshToken = if (rng.nextBoolean()) refreshPool[rng.nextInt(refreshPool.size)] else null,
                expiresInSeconds = expiryPool[rng.nextInt(expiryPool.size)],
                refreshTokenExpiresInSeconds = refreshExpiryPool[rng.nextInt(refreshExpiryPool.size)],
                scopes = responseScopePool[rng.nextInt(responseScopePool.size)],
            )
            transport.onExchange = { response }
            val code = if (rng.nextInt(10) == 0) rng.nextWeird(20) else "auth-code-123456"
            val callback = OAuthCallbackResult.Code(
                connectorId = connector.id,
                code = code,
                verifier = OAuthPkce.generateVerifier(secureRandom),
                redirectUri = VALID_REDIRECT,
                scopes = requestedScopes.toList(),
            )
            val res = runCatching { manager.exchangeCode(callback) }
            val err = res.exceptionOrNull()

            val accessValue = response.accessToken
            val tokenTypeValue = response.tokenType
            val refreshValue = response.refreshToken
            val expiresValue = response.expiresInSeconds
            val refreshExpiresValue = response.refreshTokenExpiresInSeconds
            val typeValue = tokenTypeValue.trim()
            val typeOk = typeValue.isEmpty() || typeValue.equals("Bearer", ignoreCase = true)
            val refreshOk = refreshValue == null || isValidTokenValueReference(refreshValue)
            val expiresOk = expiresValue == null || (expiresValue > 0 && expiresValue <= maxTokenLife)
            val refreshExpiresOk = refreshExpiresValue == null ||
                (refreshExpiresValue > 0 && refreshExpiresValue <= maxRefreshLife)
            val responseTokenOk = isValidTokenValueReference(accessValue) &&
                typeOk && refreshOk && expiresOk && refreshExpiresOk
            val callbackCodeOk = code.length in 1..4096 && code.all { it.code in 0x21..0x7E }
            val nonBlankResponseScopes = response.scopes?.filter { it.isNotBlank() }
            val responseScopeOk = nonBlankResponseScopes == null ||
                nonBlankResponseScopes.isEmpty() ||
                nonBlankResponseScopes.all { isValidScopeValue(it) }

            if (!callbackCodeOk) {
                if (err !is OAuthException.CallbackRejected) {
                    v.add("malformed callback code should be rejected with CallbackRejected, got $err")
                }
            } else if (!responseTokenOk || !responseScopeOk) {
                if (err == null) {
                    v.add("invalid token response accepted: access=${show(response.accessToken)} type=${show(response.tokenType)} refresh=${show(response.refreshToken)} expires=${response.expiresInSeconds} refreshExpires=${response.refreshTokenExpiresInSeconds} scopes=${response.scopes}")
                } else if (err !is OAuthException.TokenExchangeFailed) {
                    v.add("invalid token response threw ${err::class.java.name} instead of TokenExchangeFailed: ${err.message}")
                }
            } else if (err != null) {
                if (err is OAuthException.TokenExchangeFailed) {
                    v.add("valid token response rejected: access=${show(response.accessToken)} type=${show(response.tokenType)} refresh=${show(response.refreshToken)} expires=${response.expiresInSeconds} err=${err.message}")
                } else {
                    v.add("valid token response threw unexpected ${err::class.java.name}: ${err.message}")
                }
            } else {
                val snap = res.getOrThrow()
                val expectedExpiry = response.expiresInSeconds?.let { expectedExpiryMillis(clockValue, it) }
                if (snap.expiresAtMillis != expectedExpiry) {
                    v.add(
                        "grant expiresAtMillis wrong at clock=$clockValue expiresIn=${response.expiresInSeconds}: " +
                            "expected=$expectedExpiry actual=${snap.expiresAtMillis}"
                    )
                }
                val expectedScopes = nonBlankResponseScopes?.toSet()?.takeIf { it.isNotEmpty() }
                    ?: requestedScopes
                if (snap.scopes != expectedScopes) {
                    v.add("grant scopes expected=$expectedScopes actual=${snap.scopes} clock=$clockValue round=$round")
                }
                val badScope = snap.scopes.firstOrNull {
                    it.length !in 1..512 || it.any { ch -> ch.code !in 0x21..0x7E }
                }
                if (badScope != null) {
                    v.add("grant accepted scope with non-printable chars/whitespace/overlong: ${show(badScope)}")
                }
                checkSnapshotInvariant(snap, clockValue, v, "exchange snapshot")
                val stored = store.load(connector.id)
                if (stored == null) {
                    v.add("successful exchange did not persist grant")
                } else {
                    if (stored.accessToken != response.accessToken ||
                        stored.expiresAtMillis != expectedExpiry ||
                        stored.refreshToken != response.refreshToken ||
                        stored.scopes != expectedScopes
                    ) {
                        v.add("persisted grant differs from response at round=$round clock=$clockValue")
                    }
                    val expectedRefreshExpiry = response.refreshTokenExpiresInSeconds?.let {
                        expectedExpiryMillis(clockValue, it)
                    }
                    if (stored.refreshTokenExpiresAtMillis != expectedRefreshExpiry) {
                        v.add(
                            "persisted refresh expiry wrong at clock=$clockValue expires=${response.refreshTokenExpiresInSeconds}: " +
                                "expected=$expectedRefreshExpiry actual=${stored.refreshTokenExpiresAtMillis}"
                        )
                    }
                }
            }
        }

        // Targeted negative-clock overflow in addSeconds: -1 + 3600s must not be Long.MAX_VALUE.
        clockValue = -1L
        transport.onExchange = {
            OAuthTokenResponse(
                accessToken = "placeholder-token-1",
                tokenType = "Bearer",
                refreshToken = "refresh-token-1",
                expiresInSeconds = 3600L,
                scopes = setOf("read"),
            )
        }
        val negRes = runCatching {
            manager.exchangeCode(
                OAuthCallbackResult.Code(
                    connectorId = ConnectorCatalog.SLACK,
                    code = "auth-code",
                    verifier = OAuthPkce.generateVerifier(secureRandom),
                    redirectUri = VALID_REDIRECT,
                    scopes = listOf("channels:read"),
                )
            )
        }.getOrNull()
        if (negRes != null && negRes.expiresAtMillis != 3_599_999L) {
            v.add("addSeconds overflow with negative clock=-1: expected=3599999 actual=${negRes.expiresAtMillis}")
        }

        // Targeted: provider-returned scope containing a control char is persisted into grant.
        clockValue = FIXED_NOW
        transport.onExchange = {
            OAuthTokenResponse(
                accessToken = "placeholder-token-2",
                tokenType = "Bearer",
                expiresInSeconds = 3600L,
                scopes = setOf("read\u0000evil"),
            )
        }
        val controlScopeResult = runCatching {
            manager.exchangeCode(
                OAuthCallbackResult.Code(
                    connectorId = ConnectorCatalog.SLACK,
                    code = "auth-code",
                    verifier = OAuthPkce.generateVerifier(secureRandom),
                    redirectUri = VALID_REDIRECT,
                    scopes = listOf("channels:read"),
                )
            )
        }
        val controlScopeRes = controlScopeResult.getOrNull()
        val controlScopeErr = controlScopeResult.exceptionOrNull()
        if (controlScopeErr !is OAuthException.TokenExchangeFailed) {
            v.add("malformed provider scope should be rejected with TokenExchangeFailed, got $controlScopeErr")
        }
        if (controlScopeRes != null && controlScopeRes.scopes.any { sc -> sc.any { it.isISOControl() } }) {
            v.add("grantFromResponse accepted request/transport scope containing NUL control char")
        }

        // Targeted: needsRefresh subtraction overflow returns an already-expired token as valid.
        val preloadStore = InMemoryOAuthTokenStore()
        preloadStore.save(
            ConnectorCatalog.SLACK,
            OAuthTokenGrant(
                accessToken = "dummy-expired-token",
                refreshToken = null,
                expiresAtMillis = Long.MIN_VALUE + 100L,
            ),
        )
        val frozenNow = 0L
        val overflowManager = OAuthSessionManager(
            transport = FakeTransport(),
            configs = defaultConfigs(),
            store = preloadStore,
            clock = { frozenNow },
            refreshSkewMillis = 60_000L,
        )
        val preSnapshot = overflowManager.snapshot(ConnectorCatalog.SLACK)
        if (preSnapshot.status != OAuthSessionStatus.EXPIRED) {
            v.add("preload snapshot expected EXPIRED got ${preSnapshot.status}")
        }
        val accessRes = runCatching { overflowManager.accessToken(ConnectorCatalog.SLACK) }
        val expiredTokenReturned = accessRes.getOrNull()
        if (expiredTokenReturned == "dummy-expired-token") {
            v.add(
                "needsRefresh overflow: accessToken returned already-expired token for " +
                    "expiresAtMillis=${Long.MIN_VALUE + 100L} skew=60000 now=$frozenNow (snapshot=${preSnapshot.status})"
            )
        } else {
            val accessErr = accessRes.exceptionOrNull()
            if (accessErr !is OAuthException.ReauthenticationRequired && accessErr !is OAuthException.NotConnected) {
                v.add("expired grant accessToken threw unexpected $accessErr")
            }
        }

        // Redaction invariants.
        val secretAccess = "secret-access-XYZ-987"
        val secretRefresh = "secret-refresh-ABC-654"
        val secretCode = "secret-code-QWE-321"
        val secretVerifier = OAuthPkce.generateVerifier(secureRandom)
        val secretToken = "secret-revoke-token-RTY"
        val tok = secretAccess
        val grant = OAuthTokenGrant(accessToken = tok, refreshToken = secretRefresh)
        val grantString = grant.toString()
        if (grantString.contains(secretAccess) || grantString.contains(secretRefresh)) {
            v.add("OAuthTokenGrant.toString leaked token")
        }
        val responseString = OAuthTokenResponse(secretAccess, "Bearer", secretRefresh).toString()
        if (responseString.contains(secretAccess) || responseString.contains(secretRefresh)) {
            v.add("OAuthTokenResponse.toString leaked token")
        }
        val requestString = OAuthTokenRequest(
            connectorId = ConnectorCatalog.SLACK,
            clientId = "client",
            grantType = "authorization_code",
            tokenEndpoint = ConnectorCatalog.slack.tokenEndpoint,
            code = secretCode,
            codeVerifier = secretVerifier,
            redirectUri = VALID_REDIRECT,
            refreshToken = secretRefresh,
        ).toString()
        if (requestString.contains(secretCode) || requestString.contains(secretVerifier) ||
            requestString.contains(secretRefresh)
        ) {
            v.add("OAuthTokenRequest.toString leaked code/verifier/refresh_token")
        }
        val revokeString = OAuthRevokeRequest(
            ConnectorCatalog.SLACK, "client", "https://slack.com/api/auth.revoke", secretToken, "refresh_token",
        ).toString()
        if (revokeString.contains(secretToken)) v.add("OAuthRevokeRequest.toString leaked token")
        val pending = OAuthStateStore().issue(
            ConnectorCatalog.SLACK, VALID_REDIRECT, listOf("channels:read"), FIXED_NOW, 60_000L, secureRandom,
        )
        if (pending.toString().contains(pending.codeVerifier)) {
            v.add("PendingOAuthAuthorization.toString leaked verifier")
        }

        v.assertClean()
    }

    // =====================================================================
    // 5. OAuthSessionManager lifecycle state machine fuzz
    // =====================================================================

    @Test
    fun oauthSessionManagerLifecycleStateMachineFuzz() = runTest {
        val rng = Random(BASE_SEED + 5)
        val v = Violations("OAuthSessionManager lifecycle")
        val store = InMemoryOAuthTokenStore()
        val transport = FakeTransport()
        var now = FIXED_NOW
        val manager = OAuthSessionManager(
            transport = transport,
            configs = defaultConfigs(),
            store = store,
            clock = { now },
            refreshSkewMillis = 60_000L,
        )
        val pendingStates = HashMap<String, String>()
        val ids = listOf(
            ConnectorCatalog.SLACK, ConnectorCatalog.LINEAR, ConnectorCatalog.GOOGLE_GMAIL,
            ConnectorCatalog.FEISHU, ConnectorCatalog.NOTION, ConnectorCatalog.WECHAT_OPEN,
            ConnectorCatalog.GITHUB, "unknown-xyz", "",
        )

        fun configureTransport() {
            val exchangeMode = rng.nextInt(6)
            transport.onExchange = {
                when (exchangeMode) {
                    0 -> OAuthTokenResponse(
                        "access-${rng.nextInt(1000)}", "Bearer",
                        "refresh-${rng.nextInt(1000)}", 3600L, null, setOf("read"),
                    )
                    1 -> OAuthTokenResponse("", "Bearer", null, 3600L, null, null)
                    2 -> throw OAuthTransportException("invalid_grant", "bad code", 400)
                    3 -> throw RuntimeException("boom")
                    4 -> OAuthTokenResponse("access-x", "Basic", null, 3600L, null, null)
                    else -> OAuthTokenResponse("access-y", "Bearer", null, 3600L, null, setOf("a b"))
                }
            }
            val refreshMode = rng.nextInt(4)
            transport.onRefresh = {
                when (refreshMode) {
                    0 -> OAuthTokenResponse("new-access", "Bearer", "new-refresh", 3600L, 86400L, setOf("read"))
                    1 -> throw OAuthTransportException("invalid_grant", "revoked", 400)
                    2 -> throw OAuthTransportException("temporarily_unavailable", "later", 503)
                    else -> OAuthTokenResponse("bad token", "Bearer", null, 3600L, null, null)
                }
            }
            transport.onRevoke = {
                if (rng.nextInt(4) == 0) throw RuntimeException("revoke failed")
            }
        }

        fun validCallback(state: String, mode: Int): String = when (mode) {
            0 -> "$VALID_REDIRECT?state=${pct(state)}&code=code-123"
            1 -> "$VALID_REDIRECT?state=${pct(state)}&error=access_denied&error_description=user%20denied"
            2 -> "$VALID_REDIRECT?state=${pct(state)}"
            3 -> "$VALID_REDIRECT?state=${pct(state)}&code=code-123&error=access_denied"
            else -> "$VALID_REDIRECT?state=${pct(state)}&code=${pct(rng.nextWeird(30))}"
        }

        repeat(280) { round ->
            if (rng.nextInt(30) == 0) {
                now = when (rng.nextInt(6)) {
                    0 -> Long.MIN_VALUE
                    1 -> Long.MAX_VALUE
                    2 -> 0L
                    3 -> -1L
                    4 -> Long.MAX_VALUE - rng.nextLong(0, 1_000_000)
                    else -> FIXED_NOW
                }
            } else {
                val bounded = now.coerceIn(-1_000_000_000_000L, 4_000_000_000_000L)
                now = bounded + rng.nextLong(-500_000L, 6_000_000L)
            }
            configureTransport()
            val id = ids[rng.nextInt(ids.size)]
            when (rng.nextInt(9)) {
                0 -> {
                    val approved = when (rng.nextInt(4)) {
                        0 -> emptySet()
                        1 -> setOf("unknown-action")
                        2 -> ConnectorCatalog.find(id)?.approvalActions?.take(1)?.map { it.id }?.toSet() ?: emptySet()
                        else -> ConnectorCatalog.find(id)?.readOnlyActions?.take(1)?.map { it.id }?.toSet() ?: emptySet()
                    }
                    val redirect = randomRedirectCandidate(rng)
                    val res = runCatching { manager.beginAuthorization(id, redirect, approved) }
                    val err = res.exceptionOrNull()
                    if (err != null) {
                        if (err !is IllegalArgumentException) {
                            v.add("lifecycle begin threw ${err::class.java.name} id=${show(id)} redirect=${show(redirect)}")
                        }
                    } else {
                        when (val start = res.getOrThrow()) {
                            is OAuthStart.Ready -> {
                                if (!OAuthPkce.isPlausibleState(start.request.state)) {
                                    v.add("lifecycle Ready state implausible")
                                }
                                pendingStates[id] = start.request.state
                            }
                            is OAuthStart.NeedsSetup -> {
                                if (start.setup.canBeginAuthorization) {
                                    v.add("NeedsSetup has canBeginAuthorization=true")
                                }
                            }
                        }
                    }
                }
                1 -> {
                    val at = if (rng.nextInt(4) == 0) {
                        listOf(Long.MIN_VALUE, Long.MAX_VALUE, 0L, -1L, FIXED_NOW)[rng.nextInt(5)]
                    } else {
                        now
                    }
                    val res = runCatching { manager.snapshot(id, at) }
                    val err = res.exceptionOrNull()
                    if (err != null) {
                        if (err !is IllegalArgumentException) {
                            v.add("snapshot threw ${err::class.java.name} id=${show(id)}: ${err.message}")
                        }
                    } else {
                        checkSnapshotInvariant(res.getOrThrow(), at, v, "snapshot(${show(id)},$at)")
                    }
                }
                2 -> {
                    val state = pendingStates[id]
                    val raw = if (state != null && rng.nextInt(2) == 0) {
                        validCallback(state, rng.nextInt(5))
                    } else {
                        randomCallbackUri(rng)
                    }
                    val err = runCatching { manager.handleCallback(raw) }.exceptionOrNull()
                    if (err != null && err !is OAuthException.CallbackRejected) {
                        v.add("lifecycle handleCallback threw ${err::class.java.name}: ${err.message} raw=${show(raw)}")
                    }
                    if (state != null && raw.contains(pct(state))) pendingStates.remove(id)
                }
                3 -> {
                    val state = pendingStates[id]
                    val raw = if (state != null && rng.nextInt(3) != 0) {
                        validCallback(state, rng.nextInt(5))
                    } else {
                        randomCallbackUri(rng)
                    }
                    val res = runCatching { manager.completeAuthorization(raw) }
                    val err = res.exceptionOrNull()
                    if (err != null) {
                        if (err !is OAuthException) {
                            v.add("completeAuthorization threw ${err::class.java.name}: ${err.message} raw=${show(raw)}")
                        }
                    } else {
                        when (val completion = res.getOrThrow()) {
                            is OAuthCompletion.Connected -> {
                                checkSnapshotInvariant(completion.session, now, v, "complete.Connected")
                            }
                            is OAuthCompletion.Denied -> {
                                if (completion.connectorId.isBlank()) v.add("Denied blank connectorId")
                            }
                        }
                    }
                    if (state != null && raw.contains(pct(state))) pendingStates.remove(id)
                }
                4 -> {
                    val res = runCatching { manager.accessToken(id) }
                    val err = res.exceptionOrNull()
                    if (err != null) {
                        if (err !is OAuthException && err !is IllegalArgumentException) {
                            v.add("accessToken threw ${err::class.java.name}: ${err.message}")
                        }
                    } else {
                        val token = res.getOrThrow()
                        if (!isValidTokenValueReference(token)) {
                            v.add("accessToken returned malformed token ${show(token)}")
                        }
                    }
                }
                5 -> {
                    val res = runCatching { manager.refreshAccessToken(id) }
                    val err = res.exceptionOrNull()
                    if (err != null) {
                        if (err !is OAuthException && err !is IllegalArgumentException) {
                            v.add("refreshAccessToken threw ${err::class.java.name}: ${err.message}")
                        }
                    } else {
                        checkSnapshotInvariant(res.getOrThrow(), now, v, "refreshAccessToken snapshot")
                    }
                }
                6 -> {
                    val res = runCatching { manager.disconnect(id) }
                    val err = res.exceptionOrNull()
                    if (err != null) {
                        if (err !is IllegalArgumentException && err !is OAuthException) {
                            v.add("disconnect threw ${err::class.java.name}: ${err.message}")
                        }
                    } else {
                        val outcome = res.getOrThrow()
                        if (outcome.status != OAuthSessionStatus.DISCONNECTED) {
                            v.add("disconnect status=${outcome.status}")
                        }
                        if (outcome.pendingAuthorizationsCleared < 0) {
                            v.add("disconnect negative pending cleared")
                        }
                        if (outcome.remoteRevocation !in RemoteRevocationOutcome.values()) {
                            v.add("disconnect invalid remote outcome")
                        }
                        pendingStates.remove(id)
                        if (ConnectorCatalog.find(id) != null) {
                            val snap = runCatching { manager.snapshot(id) }.getOrNull()
                            if (snap != null && snap.status != OAuthSessionStatus.DISCONNECTED) {
                                v.add("post-disconnect snapshot ${snap.status} for $id at round=$round")
                            }
                        }
                    }
                }
                7 -> {
                    // Snapshot with explicit past/future instant must stay internally consistent.
                    val delta = rng.nextLong(-10_000_000L, 10_000_000L)
                    val at = when {
                        delta > 0 && now > Long.MAX_VALUE - delta -> Long.MAX_VALUE
                        delta < 0 && now < Long.MIN_VALUE - delta -> Long.MIN_VALUE
                        else -> now + delta
                    }
                    val res = runCatching { manager.snapshot(id, at) }
                    if (res.isSuccess) {
                        checkSnapshotInvariant(res.getOrThrow(), at, v, "snapshot-delta(${show(id)})")
                    } else if (res.exceptionOrNull() !is IllegalArgumentException) {
                        v.add("snapshot-delta threw ${res.exceptionOrNull()}")
                    }
                }
                else -> {
                    val raw = randomCallbackUri(rng)
                    val res = runCatching { manager.completeAuthorization(raw) }
                    val err = res.exceptionOrNull()
                    if (err != null && err !is OAuthException.CallbackRejected && err !is OAuthException) {
                        v.add("completeAuthorization(random) threw ${err::class.java.name}: ${err.message}")
                    }
                }
            }
        }

        assertEquals(true, runCatching { manager.setup("unknown-connector") }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching { manager.snapshot("unknown-connector") }.exceptionOrNull() is IllegalArgumentException)
        assertEquals(true, runCatching { manager.disconnect("unknown-connector") }.exceptionOrNull() is IllegalArgumentException)
        assertEquals(true, runCatching { manager.accessToken("unknown-connector") }.exceptionOrNull() is IllegalArgumentException)
        assertEquals(true, runCatching { manager.refreshAccessToken("unknown-connector") }.exceptionOrNull() is IllegalArgumentException)

        v.assertClean()
    }

    // =====================================================================
    // 6. OAuthHttpTokenTransport boundary validation fuzz
    // =====================================================================

    @Test
    fun oauthHttpTokenTransportValidationFuzz() = runTest {
        val rng = Random(BASE_SEED + 6)
        val v = Violations("OAuthHttpTokenTransport")
        val transport = try {
            OAuthHttpTokenTransport()
        } catch (t: Throwable) {
            v.add("constructor failed: ${t::class.java.name}: ${t.message}")
            null
        }
        if (transport == null) {
            v.assertClean()
            return@runTest
        }
        val publicConnectors = listOf(
            ConnectorCatalog.slack, ConnectorCatalog.gmail,
            ConnectorCatalog.googleCalendar, ConnectorCatalog.googleDrive, ConnectorCatalog.linear,
        )
        val brokerConnectors = listOf(
            ConnectorCatalog.feishu, ConnectorCatalog.notion, ConnectorCatalog.wechatOpen,
            ConnectorCatalog.wecom, ConnectorCatalog.github,
        )
        val unknownIds = listOf("", "unknown", "../slack", "SLACK", "slack ", "\u0000", "feishu\u0000")
        val badGrantTypes = listOf("", "authorization", "code", "REFRESH_TOKEN", "refresh_token")
        val secureRandom = SecureRandom(byteArrayOf(9, 9, 9, 9))

        fun checkOutcome(
            label: String,
            outcome: Result<*>,
            expectedError: String?,
        ) {
            val err = outcome.exceptionOrNull()
            if (outcome.isSuccess) {
                v.add("$label unexpectedly succeeded without network?")
                return
            }
            if (err !is OAuthTransportException) {
                if (err is IllegalArgumentException) {
                    v.add("$label threw raw ${err::class.java.name} (${err.message}) instead of OAuthTransportException")
                } else {
                    v.add("$label threw ${err?.let { it::class.java.name }}: ${err?.message}")
                }
                return
            }
            if (expectedError != null && err.error != expectedError) {
                v.add("$label expected error=$expectedError actual=${err.error} desc=${err.description}")
            }
        }

        repeat(300) { round ->
            when (round % 5) {
                0 -> {
                    // Unknown connector id.
                    val req = OAuthTokenRequest(
                        connectorId = unknownIds[rng.nextInt(unknownIds.size)],
                        clientId = "client-123456",
                        grantType = "authorization_code",
                        tokenEndpoint = "https://slack.com/api/oauth.v2.access",
                        code = "auth-code",
                        codeVerifier = OAuthPkce.generateVerifier(secureRandom),
                        redirectUri = VALID_REDIRECT,
                    )
                    checkOutcome("exchange(unknown)", runCatching { transport.exchange(req) }, null)
                }
                1 -> {
                    // Wrong grant type.
                    val connector = publicConnectors[rng.nextInt(publicConnectors.size)]
                    val req = OAuthTokenRequest(
                        connectorId = connector.id,
                        clientId = "client-123456",
                        grantType = badGrantTypes.filter { it != "authorization_code" }[rng.nextInt(4)],
                        tokenEndpoint = connector.tokenEndpoint,
                        code = "auth-code",
                        codeVerifier = OAuthPkce.generateVerifier(secureRandom),
                        redirectUri = VALID_REDIRECT,
                    )
                    checkOutcome("exchange(wrong grant_type)", runCatching { transport.exchange(req) }, "invalid_request")
                }
                2 -> {
                    // Broker-required connectors rejected before network.
                    val connector = brokerConnectors[rng.nextInt(brokerConnectors.size)]
                    val req = OAuthTokenRequest(
                        connectorId = connector.id,
                        clientId = "client-123456",
                        grantType = "authorization_code",
                        tokenEndpoint = connector.tokenEndpoint,
                        code = "auth-code",
                        codeVerifier = OAuthPkce.generateVerifier(secureRandom),
                        redirectUri = VALID_REDIRECT,
                    )
                    checkOutcome("exchange(broker ${connector.id})", runCatching { transport.exchange(req) }, "broker_required")
                }
                3 -> {
                    // Endpoint mismatch on public connector.
                    val connector = publicConnectors[rng.nextInt(publicConnectors.size)]
                    val badEndpoint = listOf(
                        connector.tokenEndpoint + "?x=1", connector.tokenEndpoint.replace("https://", "http://"),
                        "https://evil.example/token", "not a url", "",
                    )[rng.nextInt(5)]
                    val req = OAuthTokenRequest(
                        connectorId = connector.id,
                        clientId = "client-123456",
                        grantType = "authorization_code",
                        tokenEndpoint = badEndpoint,
                        code = "auth-code",
                        codeVerifier = OAuthPkce.generateVerifier(secureRandom),
                        redirectUri = VALID_REDIRECT,
                    )
                    checkOutcome("exchange(endpoint ${connector.id})", runCatching { transport.exchange(req) }, "invalid_endpoint")
                }
                else -> {
                    // Matching endpoint but one invalid request field: must reject before network.
                    val connector = publicConnectors[rng.nextInt(publicConnectors.size)]
                    val badField = rng.nextInt(3)
                    val code = if (badField == 0) listOf(null, "", "   ", "\t")[rng.nextInt(4)] else "auth-code"
                    val verifier = if (badField == 1) {
                        var candidate = rng.nextWeird(rng.nextInt(0, 140))
                        if (OAuthPkce.isValidVerifier(candidate)) candidate = "bad"
                        candidate
                    } else {
                        OAuthPkce.generateVerifier(secureRandom)
                    }
                    val redirect = if (badField == 2) listOf(null, "", "   ", "\n")[rng.nextInt(4)] else VALID_REDIRECT
                    val req = OAuthTokenRequest(
                        connectorId = connector.id,
                        clientId = "client-123456",
                        grantType = "authorization_code",
                        tokenEndpoint = connector.tokenEndpoint,
                        code = code,
                        codeVerifier = verifier,
                        redirectUri = redirect,
                    )
                    checkOutcome("exchange(invalid field $badField)", runCatching { transport.exchange(req) }, "invalid_request")
                }
            }

            // Refresh validation.
            when (round % 4) {
                0 -> {
                    val req = OAuthTokenRequest(
                        connectorId = unknownIds[rng.nextInt(unknownIds.size)],
                        clientId = "client-123456",
                        grantType = "refresh_token",
                        tokenEndpoint = "https://slack.com/api/oauth.v2.access",
                        refreshToken = "refresh-token",
                    )
                    checkOutcome("refresh(unknown)", runCatching { transport.refresh(req) }, null)
                }
                1 -> {
                    val connector = publicConnectors[rng.nextInt(publicConnectors.size)]
                    val req = OAuthTokenRequest(
                        connectorId = connector.id,
                        clientId = "client-123456",
                        grantType = "authorization_code",
                        tokenEndpoint = connector.effectiveRefreshEndpoint,
                        refreshToken = "refresh-token",
                    )
                    checkOutcome("refresh(wrong grant_type)", runCatching { transport.refresh(req) }, "invalid_request")
                }
                2 -> {
                    val connector = brokerConnectors[rng.nextInt(brokerConnectors.size)]
                    val req = OAuthTokenRequest(
                        connectorId = connector.id,
                        clientId = "client-123456",
                        grantType = "refresh_token",
                        tokenEndpoint = connector.effectiveRefreshEndpoint,
                        refreshToken = "refresh-token",
                    )
                    checkOutcome("refresh(broker ${connector.id})", runCatching { transport.refresh(req) }, "broker_required")
                }
                else -> {
                    val connector = publicConnectors[rng.nextInt(publicConnectors.size)]
                    if (rng.nextBoolean()) {
                        val req = OAuthTokenRequest(
                            connectorId = connector.id,
                            clientId = "client-123456",
                            grantType = "refresh_token",
                            tokenEndpoint = connector.effectiveRefreshEndpoint + "?x=1",
                            refreshToken = "refresh-token",
                        )
                        checkOutcome("refresh(endpoint ${connector.id})", runCatching { transport.refresh(req) }, "invalid_endpoint")
                    } else {
                        val req = OAuthTokenRequest(
                            connectorId = connector.id,
                            clientId = "client-123456",
                            grantType = "refresh_token",
                            tokenEndpoint = connector.effectiveRefreshEndpoint,
                            refreshToken = listOf(null, "", "   ", "\t")[rng.nextInt(4)],
                        )
                        checkOutcome("refresh(blank token)", runCatching { transport.refresh(req) }, "invalid_request")
                    }
                }
            }
        }

        // Revoke validation (no network paths).
        repeat(100) { round ->
            when (round % 4) {
                0 -> {
                    val req = OAuthRevokeRequest(
                        connectorId = unknownIds[rng.nextInt(unknownIds.size)],
                        clientId = "client-123456",
                        revocationEndpoint = "https://slack.com/api/auth.revoke",
                        token = "revoke-token",
                        tokenTypeHint = "access_token",
                    )
                    checkOutcome("revoke(unknown)", runCatching { transport.revoke(req) }, null)
                }
                1 -> {
                    val connector = brokerConnectors[rng.nextInt(brokerConnectors.size)]
                    val req = OAuthRevokeRequest(
                        connectorId = connector.id,
                        clientId = "client-123456",
                        revocationEndpoint = connector.revocationEndpoint ?: "https://example.com/revoke",
                        token = "revoke-token",
                        tokenTypeHint = "access_token",
                    )
                    checkOutcome("revoke(broker ${connector.id})", runCatching { transport.revoke(req) }, "broker_required")
                }
                2 -> {
                    val connector = publicConnectors[rng.nextInt(publicConnectors.size)]
                    val req = OAuthRevokeRequest(
                        connectorId = connector.id,
                        clientId = "client-123456",
                        revocationEndpoint = connector.revocationEndpoint + "?x=1",
                        token = "revoke-token",
                        tokenTypeHint = "refresh_token",
                    )
                    checkOutcome("revoke(endpoint ${connector.id})", runCatching { transport.revoke(req) }, "invalid_endpoint")
                }
                else -> {
                    val connector = publicConnectors[rng.nextInt(publicConnectors.size)]
                    val req = OAuthRevokeRequest(
                        connectorId = connector.id,
                        clientId = "client-123456",
                        revocationEndpoint = "",
                        token = "",
                        tokenTypeHint = null,
                    )
                    checkOutcome("revoke(empty endpoint)", runCatching { transport.revoke(req) }, "invalid_endpoint")
                }
            }
        }

        // OAuthTransportException.requiresReauthentication classification fuzz.
        val reauthErrors = setOf(
            "invalid_grant", "invalid_token", "expired_token", "invalid_refresh_token",
            "token_expired", "token_revoked", "refresh_token_expired", "refresh_token_revoked",
        )
        repeat(100) {
            val error: String? = when (rng.nextInt(5)) {
                0 -> reauthErrors.toList()[rng.nextInt(reauthErrors.size)]
                1 -> reauthErrors.toList()[rng.nextInt(reauthErrors.size)].uppercase()
                2 -> rng.nextWeird(30)
                3 -> null
                else -> ""
            }
            val ex = OAuthTransportException(error, "desc", 400)
            val expected = error != null && error in reauthErrors
            if (ex.requiresReauthentication != expected) {
                v.add("requiresReauthentication expected=$expected for error=${show(error)}")
            }
        }

        // Redaction checks.
        val request = OAuthTokenRequest(
            connectorId = ConnectorCatalog.SLACK,
            clientId = "client",
            grantType = "authorization_code",
            tokenEndpoint = ConnectorCatalog.slack.tokenEndpoint,
            code = "secret-code-XYZ",
            codeVerifier = OAuthPkce.generateVerifier(secureRandom),
            redirectUri = VALID_REDIRECT,
            refreshToken = "secret-refresh-XYZ",
        )
        if (request.toString().contains("secret-code-XYZ") || request.toString().contains("secret-refresh-XYZ")) {
            v.add("OAuthTokenRequest.toString leaked secrets")
        }

        v.assertClean()
    }

    // =====================================================================
    // 7. MailFormExtractor / MailFormPreview fuzz
    // =====================================================================

    private fun randomMailInput(rng: Random): Pair<String, String> {
        val pieces = listOf(
            "报名", "活动", "春游", "问卷", "回执", "同意书", "已取消", "截止日期: ",
            "截止: ", "请于 ", "deadline: ", "Return by ", "地点: ", "Location: ",
            "姓名: ", "学生姓名: ", "联系电话: ", "过敏信息（选填）: ", "过敏信息: ",
            "费用: ", "家长签字: ", "是否参加: ", "班级: ", "Date of birth: ",
            "Student name: ", "Allergies (optional): ", "Parent signature: ",
            "Payment: ", "备注: ", "社团: ", "2026-05-10", "2026/05/12", "2026年5月12日",
            "May 11, 2026", "May 12, 2026", "2026-02-30", "9999-12-31", "0000-01-01",
            "25:99", "12:30", "1:00 PM", "下午 3:00", "上午 12:00", "At 09:00",
            " at 09:00", "T18:00", "18:00", "10:00-11:00", "地点: 学校南门",
            "location: Room 101", "地点: x 截止: 2026-05-10", "optional", "required",
            "x".repeat(200), "报名\r\n", "姓名；张三", "a,b;c、d",
        )
        val separators = listOf("\n", ";", "、", ",", " ", "\r\n", "\u0000", "\u202E", "。")
        fun build(maxPieces: Int): String {
            val parts = ArrayList<String>()
            repeat(rng.nextInt(1, maxPieces + 1)) {
                var piece = pieces[rng.nextInt(pieces.size)]
                if (rng.nextInt(12) == 0) piece = mutateString(rng, piece, NASTY_TOKENS)
                if (rng.nextInt(20) == 0) piece += rng.nextWeird(rng.nextInt(0, 60))
                parts += piece
            }
            return parts.joinToString(separators[rng.nextInt(separators.size)])
        }
        return build(3) to build(8)
    }

    @Test
    fun mailFormExtractorMalformedInputFuzz() {
        val rng = Random(BASE_SEED + 7)
        val v = Violations("MailFormExtractor")
        val nowPool = listOf(
            LocalDateTime.of(2026, 5, 10, 12, 0)
                .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(),
            0L, -1L, Long.MIN_VALUE, Long.MAX_VALUE, FIXED_NOW,
        )
        val statusByState = mapOf(
            FormPreviewState.ACTIVE to "",
            FormPreviewState.CANCELLED to "已取消",
            FormPreviewState.EXPIRED to "已过截止日期",
        )

        repeat(300) { round ->
            val (subject, body) = randomMailInput(rng)
            val now = if (rng.nextInt(3) == 0) nowPool[rng.nextInt(nowPool.size)] else rng.nextLong()
            val result = runCatching { MailFormExtractor.extract(subject, body, now) }
            val err = result.exceptionOrNull()
            if (err != null) {
                v.add("extract threw ${err::class.java.name} now=$now subject=${show(subject)} body=${show(body)}: ${err.message}")
                return@repeat
            }
            val preview = result.getOrNull() ?: return@repeat
            if (preview.title.length > 200) v.add("title length=${preview.title.length} > 200")
            if (preview.fields.size > 100) v.add("fields size=${preview.fields.size} > 100")
            if (!preview.readOnlyPreview) v.add("readOnlyPreview must stay true")
            if (preview.deadline != null && preview.deadline.length > 220) {
                v.add("deadline too long: ${preview.deadline.length}")
            }
            if (preview.location != null && preview.location.length > 200) {
                v.add("location too long: ${preview.location.length}")
            }
            if (preview.statusNote != statusByState[preview.state]) {
                v.add("statusNote '${preview.statusNote}' does not match state=${preview.state}")
            }
            val keys = preview.fields.map { it.label.trim().lowercase() }
            if (keys.size != keys.toSet().size) v.add("duplicate normalized field keys in preview")
            for (field in preview.fields) {
                if (field.label.isBlank()) v.add("blank field label")
                if (field.value.length > 120) v.add("field value length=${field.value.length} > 120")
                if (field.kind !in FormFieldKind.values()) v.add("invalid field kind")
            }
            val wellFormedInput = !hasLoneSurrogate(subject) && !hasLoneSurrogate(body)
            if (wellFormedInput) {
                val texts = ArrayList<String>()
                texts += preview.title
                texts += preview.location ?: ""
                texts += preview.deadline ?: ""
                texts += preview.statusNote
                for (field in preview.fields) {
                    texts += field.label
                    texts += field.value
                }
                for (text in texts) {
                    if (hasLoneSurrogate(text)) {
                        v.add("well-formed input produced lone surrogate in output: '${show(text)}' subject=${show(subject)} body=${show(body)}")
                        break
                    }
                }
            }
        }

        // Targeted: title.take(200) splits a surrogate pair at MailFormPreview.kt:176.
        val titleInput = "a".repeat(199) + "😀"
        val titlePreview = runCatching { MailFormExtractor.extract(titleInput, "报名", FIXED_NOW) }.getOrNull()
        if (titlePreview == null) {
            v.add("title split case unexpectedly returned null")
        } else if (hasLoneSurrogate(titlePreview.title)) {
            v.add("MailFormPreview.kt:176 title.take(200) split surrogate pair (title=${show(titlePreview.title)})")
        }

        // Targeted: field value take(120) splits a surrogate pair at MailFormPreview.kt:192.
        val fieldBody = "报名\n社团: " + "a".repeat(119) + "😀"
        val fieldPreview = runCatching { MailFormExtractor.extract("报名", fieldBody, FIXED_NOW) }.getOrNull()
        if (fieldPreview == null) {
            v.add("field take(120) case unexpectedly returned null")
        } else {
            val badValue = fieldPreview.fields.firstOrNull { hasLoneSurrogate(it.value) }
            if (badValue != null) {
                v.add("MailFormPreview.kt:192 field value.take(120) split surrogate pair (value=${show(badValue.value)})")
            }
        }

        // Targeted: uppercase "At" is matched by the IGNORE_CASE clock regex but rejected by
        // the case-sensitive prefix whitelist at MailFormPreview.kt:139, yielding ACTIVE instead of EXPIRED.
        val atNow = LocalDateTime.of(2026, 5, 10, 12, 0)
            .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val atPreview = runCatching {
            MailFormExtractor.extract("问卷", "截止: 2026-05-10 At 09:00", atNow)
        }.getOrNull()
        val lowerPreview = runCatching {
            MailFormExtractor.extract("问卷", "截止: 2026-05-10 at 09:00", atNow)
        }.getOrNull()
        if (atPreview != null && atPreview.state != FormPreviewState.EXPIRED) {
            v.add(
                "MailFormPreview.kt:139 uppercase 'At' deadline time ignored " +
                    "(deadline=${show(atPreview.deadline)} state=${atPreview.state}, lowercase state=${lowerPreview?.state})"
            )
        }

        // Budget/truncation smoke checks (must not throw).
        val huge = runCatching {
            MailFormExtractor.extract("活动报名", "姓名:\n" + "x".repeat(30_000) + "\n已取消", FIXED_NOW)
        }
        if (huge.exceptionOrNull() != null) {
            v.add("oversized mail threw ${huge.exceptionOrNull()}")
        } else if (huge.getOrNull() != null && !huge.getOrNull()!!.truncated) {
            v.add("oversized mail did not set truncated flag")
        }

        v.assertClean()
    }

    // =====================================================================
    // 8. TripItineraryExtractor fuzz
    // =====================================================================

    private fun randomTripInput(rng: Random): Pair<String, String> {
        val pieces = listOf(
            "MU1234", "JL874", "CA925", "MU 5102", "AT123", "G101", "D302", "C2001",
            "航班", "高铁", "酒店", "Hotel Sakura", "入住", "退房", "Check-in", "Check-out",
            "会议", "Meeting", "接机", "送机", "Transfer", "地点: Tokyo", "Location: Hall A",
            "出发: PEK", "到达: NRT", "2026-06-04", "2026年6月3日", "May 11, 2026",
            "0000-01-01", "9999-12-31", "2026-02-30", "11:00-12:30", "09:00",
            "1:00 PM", "下午 3:00", "25:99", "99:99:99", "T18:00",
            "Beijing", "Shanghai", "Tokyo", "Osaka", "PEK", "NRT", "北京南", "上海虹桥",
            "->", "→", "⇒", "—", "–", "~", "至", "到达", "到", "to", "-",
            "  ", ":", ": ", " | ", "x".repeat(200), "备注", "optional",
        )
        val separators = listOf("\n", ";", "。", " ", "\r\n", "\u0000", "\u202E", ",")
        fun build(maxPieces: Int): String {
            val parts = ArrayList<String>()
            repeat(rng.nextInt(1, maxPieces + 1)) {
                var piece = pieces[rng.nextInt(pieces.size)]
                if (rng.nextInt(10) == 0) piece = mutateString(rng, piece, NASTY_TOKENS)
                if (rng.nextInt(20) == 0) piece += rng.nextWeird(rng.nextInt(0, 50))
                parts += piece
            }
            return parts.joinToString(separators[rng.nextInt(separators.size)])
        }
        return build(3) to build(9)
    }

    @Test
    fun tripItineraryExtractorMalformedInputFuzz() {
        val rng = Random(BASE_SEED + 8)
        val v = Violations("TripItineraryExtractor")
        val isoPattern = Regex("^\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}$")

        repeat(300) { round ->
            val (subject, body) = randomTripInput(rng)
            val result = runCatching { TripItineraryExtractor.extract(subject, body) }
            val err = result.exceptionOrNull()
            if (err != null) {
                v.add("extract threw ${err::class.java.name} subject=${show(subject)} body=${show(body)}: ${err.message}")
                return@repeat
            }
            val trip = result.getOrNull() ?: return@repeat
            if (trip.title.length > 200) v.add("trip title length=${trip.title.length} > 200")
            if (trip.segments.size > 256) v.add("segments size=${trip.segments.size} > 256")
            val starts = trip.segments.map { it.startTimeIso }
            val firstNull = starts.indexOfFirst { it == null }
            if (firstNull >= 0 && starts.drop(firstNull).any { it != null }) {
                v.add("null startTimeIso not sorted last: $starts")
            }
            val nonNullStarts = starts.filterNotNull()
            if (nonNullStarts.zipWithNext().any { (a, b) -> a > b }) {
                v.add("segments not sorted by startTimeIso: $nonNullStarts")
            }
            for (segment in trip.segments) {
                if (segment.title.length > 180) v.add("segment title length=${segment.title.length} > 180")
                if (segment.title.isBlank()) v.add("blank segment title")
                if (segment.startTimeIso != null && !isoPattern.matches(segment.startTimeIso)) {
                    v.add("malformed startTimeIso ${show(segment.startTimeIso)}")
                }
                if (segment.endTimeIso != null && !isoPattern.matches(segment.endTimeIso)) {
                    v.add("malformed endTimeIso ${show(segment.endTimeIso)}")
                }
                for (iso in listOfNotNull(segment.startTimeIso, segment.endTimeIso)) {
                    if (runCatching { LocalDateTime.parse(iso) }.exceptionOrNull() != null) {
                        v.add("unparseable ISO timestamp ${show(iso)}")
                    }
                }
                for (label in listOf("origin", "destination", "location")) {
                    val value = when (label) {
                        "origin" -> segment.origin
                        "destination" -> segment.destination
                        else -> segment.location
                    }
                    if (value != null) {
                        if (value.length > 160) v.add("$label length=${value.length} > 160")
                        if (value.isBlank()) v.add("$label is blank non-null")
                    }
                }
            }
            val seenConflicts = HashSet<Pair<Int, Int>>()
            for (conflict in trip.conflicts) {
                if (conflict.firstIndex !in trip.segments.indices || conflict.secondIndex !in trip.segments.indices ||
                    conflict.firstIndex >= conflict.secondIndex
                ) {
                    v.add("invalid conflict indices ${conflict.firstIndex},${conflict.secondIndex} size=${trip.segments.size}")
                }
                if (!seenConflicts.add(conflict.firstIndex to conflict.secondIndex)) {
                    v.add("duplicate conflict pair ${conflict.firstIndex},${conflict.secondIndex}")
                }
                if (conflict.reason.isBlank()) v.add("blank conflict reason")
            }
            val wellFormedInput = !hasLoneSurrogate(subject) && !hasLoneSurrogate(body)
            if (wellFormedInput) {
                val texts = ArrayList<String>()
                texts += trip.title
                texts += trip.missingInfo
                texts += trip.conflicts.map { it.reason }
                for (segment in trip.segments) {
                    texts += segment.title
                    texts += segment.code
                    texts += segment.origin ?: ""
                    texts += segment.destination ?: ""
                    texts += segment.location ?: ""
                    texts += segment.notes
                }
                for (text in texts) {
                    if (hasLoneSurrogate(text)) {
                        v.add("well-formed input produced lone surrogate in output: '${show(text)}' subject=${show(subject)} body=${show(body)}")
                        break
                    }
                }
            }
        }

        // Targeted: segment title line.take(180) splits surrogate (TripItineraryExtractor.kt:185).
        val longFlightLine = "MU1234 " + "a".repeat(172) + "😀"
        val titleTrip = runCatching { TripItineraryExtractor.extract("行程", longFlightLine) }.getOrNull()
        if (titleTrip == null) {
            v.add("segment title split case unexpectedly null")
        } else if (titleTrip.segments.firstOrNull()?.let { hasLoneSurrogate(it.title) } == true) {
            v.add("TripItineraryExtractor.kt:185 segment title.take(180) split surrogate pair")
        }

        // Targeted: destination clean().take(160) splits surrogate (TripItineraryExtractor.kt:195-196).
        val routeLine = "MU1234 Beijing to " + "a".repeat(159) + "😀"
        val routeTrip = runCatching { TripItineraryExtractor.extract("行程", routeLine) }.getOrNull()
        val routeDest = routeTrip?.segments?.firstOrNull()?.destination
        if (routeDest != null && hasLoneSurrogate(routeDest)) {
            v.add("TripItineraryExtractor.kt:195-196 destination.take(160) split surrogate pair")
        }

        // Targeted: missingInfo label item.title.take(60) splits surrogate (TripItineraryExtractor.kt:125).
        val hotelLine = "酒店 " + "a".repeat(56) + "😀"
        val hotelTrip = runCatching { TripItineraryExtractor.extract("行程", hotelLine) }.getOrNull()
        if (hotelTrip != null && hotelTrip.missingInfo.any { hasLoneSurrogate(it) }) {
            v.add("TripItineraryExtractor.kt:125 missingInfo title.take(60) split surrogate pair")
        }

        // Targeted: TripItinerary title.take(200) splits surrogate (TripItineraryExtractor.kt:145).
        val longSubject = "a".repeat(199) + "😀"
        val subjectTrip = runCatching { TripItineraryExtractor.extract(longSubject, "MU1234") }.getOrNull()
        if (subjectTrip != null && hasLoneSurrogate(subjectTrip.title)) {
            v.add("TripItineraryExtractor.kt:145 trip title.take(200) split surrogate pair")
        }

        // Oversized / boundary mail smoke checks.
        val huge = runCatching {
            TripItineraryExtractor.extract("行程", "G101\n" + "x".repeat(30_000) + "\nJL874")
        }
        if (huge.exceptionOrNull() != null) {
            v.add("oversized trip threw ${huge.exceptionOrNull()}")
        } else if (huge.getOrNull() != null && !huge.getOrNull()!!.truncated) {
            v.add("oversized trip did not set truncated flag")
        }
        assertNull(TripItineraryExtractor.extract("", ""))
        assertNull(MailFormExtractor.extract("", ""))

        v.assertClean()
    }
}
