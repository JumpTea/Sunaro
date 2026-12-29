// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.connectors.oauth.CallbackRejectionReason
import io.sunaro.app.core.connectors.oauth.ConnectorActionAccess
import io.sunaro.app.core.connectors.oauth.ConnectorCatalog
import io.sunaro.app.core.connectors.oauth.ConnectorSetupState
import io.sunaro.app.core.connectors.oauth.InMemoryOAuthTokenStore
import io.sunaro.app.core.connectors.oauth.OAuthAuthorizationRequest
import io.sunaro.app.core.connectors.oauth.OAuthCallbackResult
import io.sunaro.app.core.connectors.oauth.OAuthClientConfig
import io.sunaro.app.core.connectors.oauth.OAuthCompletion
import io.sunaro.app.core.connectors.oauth.OAuthException
import io.sunaro.app.core.connectors.oauth.OAuthHttpTokenTransport
import io.sunaro.app.core.connectors.oauth.OAuthPkce
import io.sunaro.app.core.connectors.oauth.OAuthRevokeRequest
import io.sunaro.app.core.connectors.oauth.OAuthSessionManager
import io.sunaro.app.core.connectors.oauth.OAuthSessionStatus
import io.sunaro.app.core.connectors.oauth.OAuthStart
import io.sunaro.app.core.connectors.oauth.OAuthStateStore
import io.sunaro.app.core.connectors.oauth.OAuthTokenGrant
import io.sunaro.app.core.connectors.oauth.OAuthTokenRequest
import io.sunaro.app.core.connectors.oauth.OAuthTokenResponse
import io.sunaro.app.core.connectors.oauth.OAuthTokenStore
import io.sunaro.app.core.connectors.oauth.OAuthTokenTransport
import io.sunaro.app.core.connectors.oauth.OAuthTransportException
import io.sunaro.app.core.connectors.oauth.PkceSupport
import io.sunaro.app.core.connectors.oauth.RemoteRevocationOutcome
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class OAuthConnectorsTest {
    private val now = 1_700_000_000_000L
    private val slackRedirect = "sunaro://oauth/callback"
    private val httpsRedirect = "https://app.sunaro.test/oauth/callback"
    private val slackClient = "1234567890.1234567890"
    private val linearClient = "lin_oauth_client_123456"

    private class TestClock(var value: Long)

    private class FakeTransport : OAuthTokenTransport {
        val exchanges = mutableListOf<OAuthTokenRequest>()
        val refreshes = mutableListOf<OAuthTokenRequest>()
        val revocations = mutableListOf<OAuthRevokeRequest>()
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

    private fun config(
        connectorId: String,
        clientId: String = "test-client-$connectorId-123456",
        broker: Boolean = false,
    ) = OAuthClientConfig(connectorId, clientId, broker)

    private fun manager(
        transport: FakeTransport,
        vararg configs: OAuthClientConfig,
        store: OAuthTokenStore = InMemoryOAuthTokenStore(),
        clock: () -> Long = { now },
        skew: Long = 60_000L,
    ) = OAuthSessionManager(
        transport = transport,
        configs = configs.associateBy { it.connectorId },
        store = store,
        clock = clock,
        refreshSkewMillis = skew,
    )

    private fun <T : Throwable> expectFailure(type: Class<T>, block: () -> Unit): T {
        try {
            block()
        } catch (error: Throwable) {
            if (type.isInstance(error)) return type.cast(error)
            throw AssertionError("Expected ${type.simpleName} but got ${error::class.java.name}: ${error.message}", error)
        }
        throw AssertionError("Expected ${type.simpleName} to be thrown")
    }

    private fun expectRejected(reason: CallbackRejectionReason, block: () -> Unit) {
        val error = expectFailure(OAuthException.CallbackRejected::class.java, block)
        assertEquals("Unexpected callback rejection reason", reason, error.reason)
    }

    private fun pct(value: String): String = URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    private fun callback(redirect: String, vararg params: Pair<String, String>): String =
        redirect + "?" + params.joinToString("&") { (key, value) -> "${pct(key)}=${pct(value)}" }

    private fun queryParams(url: String): Map<String, String> {
        val raw = URI(url).rawQuery ?: error("Missing query in $url")
        return raw.split('&').associate { part ->
            val key = part.substringBefore('=')
            val value = part.substringAfter('=', "")
            URLDecoder.decode(key, "UTF-8") to URLDecoder.decode(value, "UTF-8")
        }
    }

    private fun sha256Base64Url(value: String): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(
            MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.US_ASCII))
        )

    private suspend fun connectGrant(
        manager: OAuthSessionManager,
        transport: FakeTransport,
        connectorId: String,
        redirect: String,
        response: OAuthTokenResponse,
    ): OAuthAuthorizationRequest {
        val start = manager.beginAuthorization(connectorId, redirect) as OAuthStart.Ready
        transport.onExchange = { response }
        val completion = manager.completeAuthorization(
            callback(redirect, "code" to "auth-code-1", "state" to start.request.state)
        )
        assertTrue("Expected Connected but was $completion", completion is OAuthCompletion.Connected)
        return start.request
    }

    // ---- PKCE and state -------------------------------------------------------

    @Test
    fun pkceS256MatchesRfc7636AppendixBVector() {
        val verifier = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"
        assertTrue(OAuthPkce.isValidVerifier(verifier))
        assertEquals("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM", OAuthPkce.challengeS256(verifier))
        assertEquals("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM", sha256Base64Url(verifier))

        val pair = OAuthPkce.PkcePair(verifier, OAuthPkce.challengeS256(verifier))
        assertEquals("S256", pair.method)
        assertFalse(pair.toString().contains(verifier))

        expectFailure(IllegalArgumentException::class.java) { OAuthPkce.challengeS256("too-short") }
        expectFailure(IllegalArgumentException::class.java) { OAuthPkce.challengeS256("a".repeat(43) + "!") }
        expectFailure(IllegalArgumentException::class.java) { OAuthPkce.challengeS256("a".repeat(129)) }
        assertFalse(OAuthPkce.isValidVerifier("a".repeat(42)))
        assertFalse(OAuthPkce.isValidVerifier("a".repeat(43) + " "))
        assertTrue(OAuthPkce.isValidVerifier("A".repeat(43)))
        assertTrue(OAuthPkce.isValidVerifier("a".repeat(128)))
    }

    @Test
    fun generatedPkceAndStateAreRandomUrlSafeAndWithinRfcBounds() {
        val random = SecureRandom()
        val allowedVerifier = Regex("^[A-Za-z0-9\\-._~]{43,128}$")
        val allowedChallenge = Regex("^[A-Za-z0-9_-]{43}$")
        val verifiers = mutableSetOf<String>()
        repeat(64) {
            val pair = OAuthPkce.generatePkce(random)
            assertEquals(43, pair.verifier.length)
            assertTrue(allowedVerifier.matches(pair.verifier))
            assertEquals(32, Base64.getUrlDecoder().decode(pair.verifier).size)
            assertEquals(43, pair.challenge.length)
            assertTrue(allowedChallenge.matches(pair.challenge))
            assertEquals(sha256Base64Url(pair.verifier), pair.challenge)
            assertFalse(pair.verifier == pair.challenge)
            verifiers += pair.verifier
        }
        assertEquals(64, verifiers.size)

        val longest = OAuthPkce.generateVerifier(random, 96)
        assertEquals(128, longest.length)
        assertTrue(OAuthPkce.isValidVerifier(longest))
        expectFailure(IllegalArgumentException::class.java) { OAuthPkce.generateVerifier(random, 31) }
        expectFailure(IllegalArgumentException::class.java) { OAuthPkce.generateVerifier(random, 97) }

        val states = (1..32).map { OAuthPkce.generateState(random) }
        assertEquals(32, states.toSet().size)
        for (state in states) {
            assertEquals(43, state.length)
            assertTrue(OAuthPkce.isPlausibleState(state))
            assertTrue(Regex("^[A-Za-z0-9_-]{43}$").matches(state))
        }
        assertFalse(OAuthPkce.isPlausibleState("short-state"))
        assertTrue(OAuthPkce.constantTimeEquals("state-value", "state-value"))
        assertFalse(OAuthPkce.constantTimeEquals("state-value", "state-valuE"))
        expectFailure(IllegalArgumentException::class.java) { OAuthPkce.generateState(random, 15) }
    }

    @Test
    fun stateStoreConsumesExactlyOnceAndRejectsReplayExpiryAndSupersededFlows() {
        val store = OAuthStateStore()
        val ttl = 600_000L
        val first = store.issue(ConnectorCatalog.SLACK, slackRedirect, listOf("channels:read"), now, ttl)
        assertEquals(43, first.state.length)
        assertEquals(43, first.codeVerifier.length)
        assertEquals(43, first.codeChallenge.length)
        assertEquals(first.codeChallenge, OAuthPkce.challengeS256(first.codeVerifier))
        assertFalse(first.toString().contains(first.codeVerifier))
        assertNotNull(store.pendingFor(ConnectorCatalog.SLACK, now + 1))

        val accepted = store.consume(first.state, now + 100) as OAuthStateStore.ConsumeResult.Accepted
        assertEquals(first.state, accepted.authorization.state)
        assertEquals(first.codeVerifier, accepted.authorization.codeVerifier)
        assertEquals(OAuthStateStore.ConsumeResult.Unknown, store.consume(first.state, now + 101))
        assertNull(store.pendingFor(ConnectorCatalog.SLACK, now + 102))

        val expiring = store.issue(ConnectorCatalog.LINEAR, httpsRedirect, listOf("read"), now, ttl)
        val expired = store.consume(expiring.state, now + ttl)
        assertTrue(expired is OAuthStateStore.ConsumeResult.Expired)
        assertEquals(expiring.state, expiring.state)
        assertEquals(OAuthStateStore.ConsumeResult.Unknown, store.consume(expiring.state, now + ttl + 1))

        // A newer authorization supersedes the earlier pending state for the same connector.
        val old = store.issue(ConnectorCatalog.SLACK, slackRedirect, listOf("channels:read"), now, ttl)
        val fresh = store.issue(ConnectorCatalog.SLACK, slackRedirect, listOf("channels:read"), now + 1, ttl)
        assertEquals(OAuthStateStore.ConsumeResult.Unknown, store.consume(old.state, now + 2))
        assertTrue(store.consume(fresh.state, now + 2) is OAuthStateStore.ConsumeResult.Accepted)

        store.issue(ConnectorCatalog.LINEAR, httpsRedirect, listOf("read"), now, ttl)
        assertEquals(1, store.discardConnector(ConnectorCatalog.LINEAR))
        assertEquals(0, store.size(now + 3))
        store.issue(ConnectorCatalog.LINEAR, httpsRedirect, listOf("read"), now, ttl)
        store.issue(ConnectorCatalog.SLACK, slackRedirect, listOf("channels:read"), now, ttl)
        store.clear()
        assertEquals(0, store.size(now))

        // Capacity is bounded; the oldest pending authorization is evicted.
        val bounded = OAuthStateStore(maxPending = 2)
        val a = bounded.issue("a", slackRedirect, listOf("x"), now, ttl)
        bounded.issue("b", slackRedirect, listOf("x"), now + 1, ttl)
        bounded.issue("c", slackRedirect, listOf("x"), now + 2, ttl)
        assertEquals(2, bounded.size(now + 3))
        assertEquals(OAuthStateStore.ConsumeResult.Unknown, bounded.consume(a.state, now + 3))
        expectFailure(IllegalArgumentException::class.java) { OAuthStateStore(maxPending = 0) }
    }

    // ---- catalog --------------------------------------------------------------

    @Test
    fun catalogDeclaresRequiredProvidersWithOfficialHttpsEndpoints() {
        val required = setOf(
            "feishu", "dingtalk", "slack", "notion", "google-gmail", "google-calendar", "google-drive",
            "wechat-open", "wecom", "github", "linear",
        )
        val ids = ConnectorCatalog.all.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
        assertTrue(ids.containsAll(required))
        assertEquals(ids.size, ConnectorCatalog.all.map { it.displayName }.toSet().size)
        for (connector in ConnectorCatalog.all) {
            assertSame(connector, ConnectorCatalog.require(connector.id))
            for (endpoint in listOfNotNull(
                connector.authorizationEndpoint, connector.tokenEndpoint,
                connector.refreshEndpoint, connector.revocationEndpoint,
            )) {
                val uri = URI(endpoint)
                assertEquals("https", uri.scheme.lowercase())
                assertTrue(uri.host.isNotBlank())
                assertNull(uri.rawUserInfo)
                assertNull(uri.rawQuery)
                assertNull(uri.rawFragment)
            }
            for (page in listOf(connector.consoleUrl, connector.documentationUrl)) {
                val uri = URI(page)
                assertEquals("https", uri.scheme.lowercase())
                assertTrue(uri.host.isNotBlank())
                assertNull(uri.rawUserInfo)
            }
            assertTrue(connector.summary.isNotBlank())
            assertTrue(connector.setupNotes.isNotEmpty())
        }

        val feishu = ConnectorCatalog.require("feishu")
        assertEquals("https://accounts.feishu.cn/open-apis/authen/v1/authorize", feishu.authorizationEndpoint)
        assertEquals("https://accounts.feishu.cn/oauth/v3/token", feishu.tokenEndpoint)
        assertEquals(PkceSupport.S256, feishu.pkceSupport)
        assertTrue(feishu.requiresBroker)
        assertEquals("offline_access", feishu.refreshScope)

        val slack = ConnectorCatalog.require("slack")
        assertEquals("https://slack.com/oauth/v2/authorize", slack.authorizationEndpoint)
        assertEquals("https://slack.com/api/oauth.v2.access", slack.tokenEndpoint)
        assertEquals("https://slack.com/api/auth.revoke", slack.revocationEndpoint)
        assertEquals("user_scope", slack.scopeParameterName)
        assertTrue(slack.supportsPkce)
        assertFalse(slack.requiresBroker)

        val notion = ConnectorCatalog.require("notion")
        assertEquals("https://api.notion.com/v1/oauth/authorize", notion.authorizationEndpoint)
        assertEquals("https://api.notion.com/v1/oauth/token", notion.tokenEndpoint)
        assertNull(notion.scopeParameterName)
        assertEquals(mapOf("owner" to "user"), notion.extraAuthorizationParameters)
        assertEquals(PkceSupport.UNSUPPORTED, notion.pkceSupport)
        assertTrue(notion.requiresBroker)

        for (id in listOf("google-gmail", "google-calendar", "google-drive")) {
            val google = ConnectorCatalog.require(id)
            assertEquals("https://accounts.google.com/o/oauth2/v2/auth", google.authorizationEndpoint)
            assertEquals("https://oauth2.googleapis.com/token", google.tokenEndpoint)
            assertEquals("https://oauth2.googleapis.com/revoke", google.revocationEndpoint)
            assertEquals("offline", google.extraAuthorizationParameters["access_type"])
            assertTrue(google.supportsPkce)
            assertFalse(google.requiresBroker)
        }

        val wechat = ConnectorCatalog.require("wechat-open")
        assertEquals("https://open.weixin.qq.com/connect/qrconnect", wechat.authorizationEndpoint)
        assertEquals("https://api.weixin.qq.com/sns/oauth2/access_token", wechat.tokenEndpoint)
        assertEquals("https://api.weixin.qq.com/sns/oauth2/refresh_token", wechat.refreshEndpoint)
        assertEquals("appid", wechat.clientIdParameterName)
        assertEquals("wechat_redirect", wechat.authorizationFragment)
        assertEquals(PkceSupport.UNSUPPORTED, wechat.pkceSupport)
        assertTrue(wechat.requiresBroker)

        val wecom = ConnectorCatalog.require("wecom")
        assertEquals("https://open.weixin.qq.com/connect/oauth2/authorize", wecom.authorizationEndpoint)
        assertEquals("https://qyapi.weixin.qq.com/cgi-bin/auth/getuserinfo", wecom.tokenEndpoint)
        assertEquals("appid", wecom.clientIdParameterName)
        assertEquals("wechat_redirect", wecom.authorizationFragment)
        assertEquals(PkceSupport.UNSUPPORTED, wecom.pkceSupport)
        assertTrue(wecom.requiresBroker)

        val github = ConnectorCatalog.require("github")
        assertEquals("https://github.com/login/oauth/authorize", github.authorizationEndpoint)
        assertEquals("https://github.com/login/oauth/access_token", github.tokenEndpoint)
        assertEquals(PkceSupport.S256, github.pkceSupport)
        assertTrue(github.requiresBroker)

        val linear = ConnectorCatalog.require("linear")
        assertEquals("https://linear.app/oauth/authorize", linear.authorizationEndpoint)
        assertEquals("https://api.linear.app/oauth/token", linear.tokenEndpoint)
        assertEquals("https://api.linear.app/oauth/revoke", linear.revocationEndpoint)
        assertTrue(linear.supportsPkce)
        assertFalse(linear.requiresBroker)

        assertNull(ConnectorCatalog.find("unknown-connector"))
        expectFailure(IllegalArgumentException::class.java) { ConnectorCatalog.require("unknown-connector") }
    }

    @Test
    fun catalogEnforcesLeastPrivilegeAndReadOnlyVersusApprovalBoundaries() {
        val forbiddenReadScopes = setOf(
            "chat:write", "im:message.send_as_user", "im:message", "calendar:calendar",
            "docx:document", "docx:document:write_only", "calendar.events", "gmail.send",
            "gmail.modify", "drive.file", "https://www.googleapis.com/auth/drive",
            "https://www.googleapis.com/auth/gmail.modify", "https://www.googleapis.com/auth/gmail.send",
            "https://www.googleapis.com/auth/calendar.events", "https://www.googleapis.com/auth/drive.file",
            "public_repo", "repo", "issues:create", "comments:create", "write", "admin",
            "insert_content", "update_content", "snsapi_userinfo", "snsapi_privateinfo",
        )
        for (connector in ConnectorCatalog.all) {
            assertTrue("${connector.id} needs read-only actions", connector.readOnlyActions.isNotEmpty())
            assertTrue(connector.readOnlyActions.all { it.access == ConnectorActionAccess.READ_ONLY })
            assertTrue(connector.approvalActions.all { it.access == ConnectorActionAccess.REQUIRES_APPROVAL })
            assertTrue(connector.actions.map { it.id }.toSet().size == connector.actions.size)

            val defaults = connector.authorizationScopes()
            assertEquals(connector.readOnlyScopes, defaults)
            assertTrue("${connector.id} leaks a write scope by default", defaults.none { it in forbiddenReadScopes })
            assertTrue(defaults.none { it in connector.approvalScopes })

            for (action in connector.approvalActions) {
                val approved = connector.authorizationScopes(setOf(action.id))
                assertTrue(approved.containsAll(defaults))
                assertTrue(approved.containsAll(action.scopes))
                assertTrue(action.scopes.none { it in defaults })
                for (other in connector.approvalActions.filter { it.id != action.id }) {
                    assertTrue(
                        "${connector.id} leaked unapproved action ${other.id}",
                        other.scopes.filter { it !in defaults }.none { it in approved },
                    )
                }
            }
            expectFailure(IllegalArgumentException::class.java) {
                connector.authorizationScopes(setOf("unknown-action"))
            }
            expectFailure(IllegalArgumentException::class.java) {
                connector.authorizationScopes(setOf(connector.readOnlyActions.first().id))
            }
        }

        val feishu = ConnectorCatalog.require("feishu")
        val feishuDefaults = feishu.authorizationScopes()
        assertTrue(
            feishuDefaults.containsAll(
                listOf("offline_access", "im:message:readonly", "calendar:calendar:readonly", "docx:document:readonly")
            )
        )
        assertFalse(feishuDefaults.contains("im:message.send_as_user"))
        assertFalse(feishuDefaults.contains("calendar:calendar"))
        assertFalse(feishuDefaults.contains("docx:document:write_only"))
        val feishuSend = feishu.authorizationScopes(setOf("send-message"))
        assertTrue(feishuSend.contains("offline_access"))
        assertTrue(feishuSend.contains("im:message.send_as_user"))
        assertFalse(feishuSend.contains("calendar:calendar"))
        assertEquals(
            setOf("im:message.send_as_user", "calendar:calendar", "docx:document", "im:message", "task:task:write"),
            feishu.approvalScopes.toSet(),
        )

        val slack = ConnectorCatalog.require("slack")
        val slackDefaults = slack.authorizationScopes()
        assertEquals(
            listOf(
                "channels:read", "channels:history", "groups:read", "groups:history",
                "im:read", "im:history", "users:read",
            ),
            slackDefaults,
        )
        assertFalse(slackDefaults.contains("chat:write"))
        assertEquals(listOf("chat:write"), slack.approvalScopes)
        assertTrue(slack.authorizationScopes(setOf("post-message")).contains("chat:write"))

        val gmail = ConnectorCatalog.require("google-gmail")
        assertEquals(listOf("https://www.googleapis.com/auth/gmail.readonly"), gmail.authorizationScopes())
        assertEquals(listOf("https://www.googleapis.com/auth/gmail.send", "https://www.googleapis.com/auth/gmail.modify"), gmail.approvalScopes)

        val calendar = ConnectorCatalog.require("google-calendar")
        assertEquals(listOf("https://www.googleapis.com/auth/calendar.readonly"), calendar.authorizationScopes())
        assertEquals(listOf("https://www.googleapis.com/auth/calendar.events", "https://www.googleapis.com/auth/calendar"), calendar.approvalScopes)

        val drive = ConnectorCatalog.require("google-drive")
        assertEquals(listOf("https://www.googleapis.com/auth/drive.readonly"), drive.authorizationScopes())
        assertEquals(listOf("https://www.googleapis.com/auth/drive.file", "https://www.googleapis.com/auth/drive"), drive.approvalScopes)
        assertFalse(drive.authorizationScopes().contains("https://www.googleapis.com/auth/drive"))
        assertFalse(drive.authorizationScopes(setOf("edit-app-files")).contains("https://www.googleapis.com/auth/drive"))

        val notion = ConnectorCatalog.require("notion")
        assertEquals(listOf("read_content"), notion.readOnlyScopes)
        assertEquals(setOf("insert_content", "update_content"), notion.approvalScopes.toSet())
        assertFalse(notion.supportsPkce)

        val wechat = ConnectorCatalog.require("wechat-open")
        assertEquals(listOf("snsapi_login"), wechat.readOnlyScopes)
        assertTrue(wechat.approvalActions.isEmpty())

        val wecom = ConnectorCatalog.require("wecom")
        assertEquals(listOf("snsapi_base"), wecom.readOnlyScopes)
        assertTrue(wecom.approvalActions.isEmpty())

        val github = ConnectorCatalog.require("github")
        assertEquals(listOf("read:user", "user:email"), github.readOnlyScopes)
        assertEquals(listOf("public_repo"), github.approvalScopes)
        assertTrue(github.supportsPkce)

        val linear = ConnectorCatalog.require("linear")
        assertEquals(listOf("read"), linear.readOnlyScopes)
        assertEquals(setOf("issues:create", "comments:create"), linear.approvalScopes.toSet())
        assertFalse(linear.readOnlyScopes.contains("write"))
        assertFalse(linear.readOnlyScopes.contains("admin"))
    }

    @Test
    fun unconfiguredClientIdGivesGuidedSetupAndNeverClaimsConnection() {
        for (connector in ConnectorCatalog.all) {
            for (bad in listOf(null, "", "   ", "your_client_id", "changeme", "short", "has space id", "client_id")) {
                val setup = ConnectorCatalog.setup(connector.id, bad)
                assertEquals(connector.id, setup.connectorId)
                assertEquals(ConnectorSetupState.NEEDS_CONFIGURATION, setup.state)
                assertFalse(setup.canBeginAuthorization)
                assertTrue(setup.message.contains("待配置"))
                assertTrue(setup.message.contains("尚未连接"))
                assertFalse(setup.message.contains("已连接"))
                assertTrue(setup.onboarding.consoleUrl.startsWith("https://"))
                assertTrue(setup.onboarding.documentationUrl.startsWith("https://"))
                assertEquals(ConnectorCatalog.defaultRedirect(connector.id), setup.onboarding.callbackUriExample)
                assertTrue(setup.onboarding.steps.any { it.contains("Client ID") })
                assertTrue(setup.onboarding.steps.any { it.contains("Client Secret") })
                assertFalse(setup.onboarding.steps.any { it.contains("已连接") })
            }
        }
        assertFalse(ConnectorCatalog.isUsableClientId(null))
        assertFalse(ConnectorCatalog.isUsableClientId("your-client-id"))
        assertFalse(ConnectorCatalog.isUsableClientId("replace-with-client-id"))
        assertFalse(ConnectorCatalog.isUsableClientId("abc\tdef"))
        assertTrue(ConnectorCatalog.isUsableClientId("cli_a1b2c3d4e5f6g7h8"))

        for (id in listOf("slack", "google-gmail", "google-calendar", "google-drive", "linear")) {
            val setup = ConnectorCatalog.setup(id, "valid-client-id-$id")
            assertEquals(id, setup.state, ConnectorSetupState.READY)
            assertTrue(setup.canBeginAuthorization)
            assertTrue(setup.message.contains("尚未连接"))
            assertFalse(setup.message.contains("已连接"))
            assertFalse(ConnectorCatalog.require(id).requiresBroker)
        }
        for (id in listOf("feishu", "github", "notion", "dingtalk")) {
            val pending = ConnectorCatalog.setup(id, "valid-client-id-$id")
            assertEquals(ConnectorSetupState.NEEDS_BROKER, pending.state)
            assertFalse(pending.canBeginAuthorization)
            assertTrue(pending.message.contains("代理"))
            assertTrue(pending.message.contains("尚未连接"))
            val ready = ConnectorCatalog.setup(id, "valid-client-id-$id", brokerConfigured = true)
            assertEquals(ConnectorSetupState.READY, ready.state)
            assertTrue(ready.canBeginAuthorization)
            assertTrue(ready.message.contains("尚未连接"))
        }
        for (id in listOf("wechat-open", "wecom")) {
            for (broker in listOf(false, true)) {
                val setup = ConnectorCatalog.setup(id, "valid-client-id-$id", brokerConfigured = broker)
                assertEquals(ConnectorSetupState.NEEDS_BROKER, setup.state)
                assertFalse(setup.canBeginAuthorization)
                assertTrue(setup.message.contains("尚未连接"))
            }
        }
    }

    // ---- authorization URL ----------------------------------------------------

    @Test
    fun managerBuildsPkceAuthorizationUrlOnlyForReadyConnectors() {
        val transport = FakeTransport()

        val empty = manager(transport)
        val missing = empty.beginAuthorization(ConnectorCatalog.SLACK, slackRedirect)
        assertTrue(missing is OAuthStart.NeedsSetup)
        assertEquals(ConnectorSetupState.NEEDS_CONFIGURATION, (missing as OAuthStart.NeedsSetup).setup.state)
        assertEquals(OAuthSessionStatus.DISCONNECTED, empty.snapshot(ConnectorCatalog.SLACK).status)
        assertFalse(empty.snapshot(ConnectorCatalog.SLACK).connected)

        val placeholder = manager(transport, config(ConnectorCatalog.SLACK, "your_client_id"))
        val placeholderStart = placeholder.beginAuthorization(ConnectorCatalog.SLACK, slackRedirect)
        assertEquals(
            ConnectorSetupState.NEEDS_CONFIGURATION,
            (placeholderStart as OAuthStart.NeedsSetup).setup.state,
        )
        assertTrue(transport.exchanges.isEmpty())

        val brokerPending = manager(
            transport,
            config(ConnectorCatalog.FEISHU, "cli_a1b2c3d4e5f6g7h8"),
            config(ConnectorCatalog.GITHUB, "gh_client_123456"),
            config(ConnectorCatalog.NOTION, "notion-client-123456"),
        )
        assertEquals(
            ConnectorSetupState.NEEDS_BROKER,
            (brokerPending.beginAuthorization(ConnectorCatalog.FEISHU, httpsRedirect) as OAuthStart.NeedsSetup).setup.state,
        )
        assertEquals(
            ConnectorSetupState.NEEDS_BROKER,
            (brokerPending.beginAuthorization(ConnectorCatalog.GITHUB, httpsRedirect) as OAuthStart.NeedsSetup).setup.state,
        )
        assertEquals(
            ConnectorSetupState.NEEDS_BROKER,
            (brokerPending.beginAuthorization(ConnectorCatalog.NOTION, httpsRedirect) as OAuthStart.NeedsSetup).setup.state,
        )

        // Feishu becomes usable only with an explicit service-side broker, still with S256 and offline_access.
        val feishuManager = manager(transport, config(ConnectorCatalog.FEISHU, "cli_a1b2c3d4e5f6g7h8", broker = true))
        val feishuStart = feishuManager.beginAuthorization(ConnectorCatalog.FEISHU, httpsRedirect) as OAuthStart.Ready
        val feishuParams = queryParams(feishuStart.request.authorizationUrl)
        assertEquals("S256", feishuParams["code_challenge_method"])
        assertEquals("cli_a1b2c3d4e5f6g7h8", feishuParams["client_id"])
        val feishuScopes = feishuParams.getValue("scope").split(" ")
        assertTrue(feishuScopes.contains("offline_access"))
        assertTrue(feishuScopes.contains("im:message:readonly"))
        assertFalse(feishuScopes.contains("im:message.send_as_user"))

        val slackManager = manager(transport, config(ConnectorCatalog.SLACK, slackClient))
        val start = slackManager.beginAuthorization(ConnectorCatalog.SLACK, slackRedirect) as OAuthStart.Ready
        val uri = URI(start.request.authorizationUrl)
        assertEquals("https", uri.scheme)
        assertEquals("slack.com", uri.host)
        assertEquals("/oauth/v2/authorize", uri.path)
        assertNull(uri.fragment)
        val params = queryParams(start.request.authorizationUrl)
        assertEquals("code", params["response_type"])
        assertEquals(slackClient, params["client_id"])
        assertEquals(slackRedirect, params["redirect_uri"])
        assertEquals(start.request.state, params["state"])
        assertEquals("S256", params["code_challenge_method"])
        assertEquals(43, params.getValue("code_challenge").length)
        val scopes = params.getValue("user_scope").split(",")
        assertEquals(ConnectorCatalog.slack.readOnlyScopes, scopes)
        assertEquals(start.request.scopes, scopes)
        assertFalse(scopes.contains("chat:write"))
        assertNull(params["scope"])
        assertNull(params["client_secret"])
        assertFalse(start.request.authorizationUrl.contains("verifier"))

        val pending = slackManager.snapshot(ConnectorCatalog.SLACK)
        assertEquals(OAuthSessionStatus.AUTHORIZATION_PENDING, pending.status)
        assertFalse(pending.connected)
        assertEquals(start.request.expiresAtMillis, pending.pendingAuthorizationExpiresAtMillis)

        val linearManager = manager(transport, config(ConnectorCatalog.LINEAR, linearClient))
        val linearStart = linearManager.beginAuthorization(
            ConnectorCatalog.LINEAR, httpsRedirect, setOf("create-issue"),
        ) as OAuthStart.Ready
        val linearParams = queryParams(linearStart.request.authorizationUrl)
        assertEquals("read,issues:create", linearParams["scope"])
        assertEquals("S256", linearParams["code_challenge_method"])
        expectFailure(IllegalArgumentException::class.java) {
            linearManager.beginAuthorization(ConnectorCatalog.LINEAR, httpsRedirect, setOf("read"))
        }
        expectFailure(IllegalArgumentException::class.java) {
            linearManager.beginAuthorization(ConnectorCatalog.LINEAR, httpsRedirect, setOf("admin"))
        }

        val googleManager = manager(
            transport,
            config(ConnectorCatalog.GOOGLE_GMAIL, "google-client-id-123456.apps.googleusercontent.com"),
        )
        val gmailStart = googleManager.beginAuthorization(ConnectorCatalog.GOOGLE_GMAIL, httpsRedirect) as OAuthStart.Ready
        val gmailParams = queryParams(gmailStart.request.authorizationUrl)
        assertEquals("offline", gmailParams["access_type"])
        assertEquals("true", gmailParams["include_granted_scopes"])
        assertEquals("https://www.googleapis.com/auth/gmail.readonly", gmailParams["scope"])
        assertEquals("S256", gmailParams["code_challenge_method"])
        assertFalse(gmailParams.getValue("scope").contains("gmail.send"))
    }

    @Test
    fun managerRejectsUnsafeOrNonExactRedirectUris() {
        val manager = manager(FakeTransport(), config(ConnectorCatalog.SLACK, slackClient))
        val accepted = listOf(
            "https://app.sunaro.test/oauth/callback",
            "http://127.0.0.1:8080/oauth/callback",
            "http://localhost:53682/cb",
            "http://[::1]:9000/oauth/callback",
            slackRedirect,
        )
        for (redirect in accepted) {
            assertTrue(redirect, manager.beginAuthorization(ConnectorCatalog.SLACK, redirect) is OAuthStart.Ready)
        }
        val rejected = listOf(
            "",
            "http://example.com/oauth/callback",
            "http://127.0.0.1/oauth/callback",
            "javascript:alert(1)",
            "file:///tmp/cb",
            "other://oauth/callback",
            "https://" + "user" + ":" + "pass@example.com/cb",
            "https://example.com/cb#frag",
            "https://example.com/cb?a=1",
            "https://example.com/cb\n",
            "https://exa mple.com/cb",
            "sunaro:oauth/callback",
            "sunaro:///callback",
            "sunaro://oauth:123/callback",
            "https://example.com:0/cb",
        )
        for (redirect in rejected) {
            expectFailure(IllegalArgumentException::class.java) {
                manager.beginAuthorization(ConnectorCatalog.SLACK, redirect)
            }
        }
    }

    // ---- callback validation --------------------------------------------------

    @Test
    fun callbackValidationConsumesStateOnceAndRejectsReplay() {
        val transport = FakeTransport()
        val manager = manager(transport, config(ConnectorCatalog.SLACK, slackClient))
        val start = manager.beginAuthorization(ConnectorCatalog.SLACK, slackRedirect) as OAuthStart.Ready
        val params = queryParams(start.request.authorizationUrl)
        val callbackUri = callback(
            slackRedirect, "code" to "auth-code_123", "state" to start.request.state,
        )

        // A wrong state is rejected without consuming the real pending authorization.
        expectRejected(CallbackRejectionReason.INVALID_STATE) {
            manager.handleCallback(callback(slackRedirect, "code" to "auth-code_123", "state" to "B".repeat(43)))
        }
        assertEquals(OAuthSessionStatus.AUTHORIZATION_PENDING, manager.snapshot(ConnectorCatalog.SLACK).status)

        val result = manager.handleCallback(callbackUri) as OAuthCallbackResult.Code
        assertEquals(ConnectorCatalog.SLACK, result.connectorId)
        assertEquals("auth-code_123", result.code)
        assertEquals(start.request.redirectUri, result.redirectUri)
        assertEquals(start.request.scopes, result.scopes)
        assertTrue(OAuthPkce.isValidVerifier(result.verifier))
        assertEquals(params["code_challenge"], OAuthPkce.challengeS256(result.verifier))
        assertFalse(result.toString().contains(result.verifier))
        assertFalse(result.toString().contains(result.code))
        assertTrue(transport.exchanges.isEmpty())

        // Replaying the identical callback fails (one-time state consumption).
        expectRejected(CallbackRejectionReason.INVALID_STATE) { manager.handleCallback(callbackUri) }
        expectRejected(CallbackRejectionReason.INVALID_STATE) {
            manager.handleCallback(callback(slackRedirect, "code" to "other", "state" to "C".repeat(43)))
        }
        assertEquals(OAuthSessionStatus.DISCONNECTED, manager.snapshot(ConnectorCatalog.SLACK).status)
    }

    @Test
    fun callbackValidationRejectsWrongRedirectMalformedInputsAndErrorCodes() {
        val transport = FakeTransport()
        val clock = TestClock(now)
        val manager = manager(transport, config(ConnectorCatalog.SLACK, slackClient), clock = { clock.value })
        fun begin(): OAuthAuthorizationRequest =
            (manager.beginAuthorization(ConnectorCatalog.SLACK, slackRedirect) as OAuthStart.Ready).request

        var start = begin()
        expectRejected(CallbackRejectionReason.FRAGMENT_NOT_ALLOWED) {
            manager.handleCallback(callback(slackRedirect, "code" to "abc", "state" to start.state) + "#frag")
        }
        expectRejected(CallbackRejectionReason.MISSING_STATE) {
            manager.handleCallback(callback(slackRedirect, "code" to "abc"))
        }
        expectRejected(CallbackRejectionReason.DUPLICATE_PARAMETER) {
            manager.handleCallback(
                callback(slackRedirect, "code" to "abc", "state" to start.state, "state" to start.state)
            )
        }
        expectRejected(CallbackRejectionReason.MALFORMED_CALLBACK) { manager.handleCallback("not a valid uri") }
        expectRejected(CallbackRejectionReason.MALFORMED_CALLBACK) {
            manager.handleCallback("$slackRedirect?state=%ZZ")
        }
        expectRejected(CallbackRejectionReason.UNSAFE_CALLBACK) {
            manager.handleCallback("sunaro://user@oauth/callback?code=abc&state=${start.state}")
        }
        // Structural rejections before state lookup did not consume the pending state.
        assertEquals(
            "abc",
            (manager.handleCallback(callback(slackRedirect, "code" to "abc", "state" to start.state)) as OAuthCallbackResult.Code).code,
        )

        // A valid state with the wrong redirect is rejected and cannot be replayed afterwards.
        start = begin()
        expectRejected(CallbackRejectionReason.REDIRECT_URI_MISMATCH) {
            manager.handleCallback(callback("sunaro://oauth/other", "code" to "abc", "state" to start.state))
        }
        expectRejected(CallbackRejectionReason.INVALID_STATE) {
            manager.handleCallback(callback(slackRedirect, "code" to "abc", "state" to start.state))
        }

        val httpsManager = manager(transport, config(ConnectorCatalog.LINEAR, linearClient), clock = { clock.value })
        var httpsStart = httpsManager.beginAuthorization(ConnectorCatalog.LINEAR, httpsRedirect) as OAuthStart.Ready
        expectRejected(CallbackRejectionReason.REDIRECT_URI_MISMATCH) {
            httpsManager.handleCallback(
                callback("https://app.sunaro.test:444/oauth/callback", "code" to "abc", "state" to httpsStart.request.state)
            )
        }
        httpsStart = httpsManager.beginAuthorization(ConnectorCatalog.LINEAR, httpsRedirect) as OAuthStart.Ready
        expectRejected(CallbackRejectionReason.REDIRECT_URI_MISMATCH) {
            httpsManager.handleCallback(
                callback("https://evil.sunaro.test/oauth/callback", "code" to "abc", "state" to httpsStart.request.state)
            )
        }
        // Scheme/host comparison is case-insensitive and default https:443 matches an omitted port.
        httpsStart = httpsManager.beginAuthorization(ConnectorCatalog.LINEAR, httpsRedirect) as OAuthStart.Ready
        assertEquals(
            "abc",
            (
                httpsManager.handleCallback(
                    "HTTPS://APP.SUNARO.TEST:443/oauth/callback?code=abc&state=${httpsStart.request.state}"
                ) as OAuthCallbackResult.Code
                ).code,
        )

        // Provider denial is surfaced as Denied, consumes state, and never calls token exchange.
        start = begin()
        val denied = manager.handleCallback(
            callback(
                slackRedirect, "error" to "access_denied",
                "error_description" to "user denied", "state" to start.state,
            )
        )
        assertTrue(denied is OAuthCallbackResult.Denied)
        assertEquals("access_denied", (denied as OAuthCallbackResult.Denied).error)
        assertEquals("user denied", denied.description)
        expectRejected(CallbackRejectionReason.INVALID_STATE) {
            manager.handleCallback(callback(slackRedirect, "error" to "access_denied", "state" to start.state))
        }
        assertEquals(OAuthSessionStatus.DISCONNECTED, manager.snapshot(ConnectorCatalog.SLACK).status)

        start = begin()
        expectRejected(CallbackRejectionReason.CONFLICTING_RESPONSE) {
            manager.handleCallback(
                callback(slackRedirect, "code" to "abc", "error" to "access_denied", "state" to start.state)
            )
        }
        start = begin()
        expectRejected(CallbackRejectionReason.DUPLICATE_PARAMETER) {
            manager.handleCallback(
                callback(slackRedirect, "code" to "a", "code" to "b", "state" to start.state)
            )
        }
        start = begin()
        expectRejected(CallbackRejectionReason.MISSING_CODE) {
            manager.handleCallback(callback(slackRedirect, "state" to start.state))
        }
        start = begin()
        expectRejected(CallbackRejectionReason.INVALID_CODE) {
            manager.handleCallback(callback(slackRedirect, "code" to "has space", "state" to start.state))
        }
        start = begin()
        expectRejected(CallbackRejectionReason.INVALID_ERROR_CODE) {
            manager.handleCallback(callback(slackRedirect, "error" to "Access Denied!", "state" to start.state))
        }

        start = begin()
        val deniedCompletion = runBlocking {
            manager.completeAuthorization(
                callback(slackRedirect, "error" to "access_denied", "state" to start.state)
            )
        }
        assertTrue(deniedCompletion is OAuthCompletion.Denied)
        assertEquals(OAuthSessionStatus.DISCONNECTED, manager.snapshot(ConnectorCatalog.SLACK).status)
        assertTrue(transport.exchanges.isEmpty())
    }

    @Test
    fun expiredCallbackStateIsRejectedAndCannotBeReplayed() {
        val transport = FakeTransport()
        val clock = TestClock(now)
        val manager = manager(transport, config(ConnectorCatalog.SLACK, slackClient), clock = { clock.value })
        val start = manager.beginAuthorization(ConnectorCatalog.SLACK, slackRedirect) as OAuthStart.Ready
        clock.value = start.request.expiresAtMillis
        val uri = callback(slackRedirect, "code" to "abc", "state" to start.request.state)
        expectRejected(CallbackRejectionReason.EXPIRED_STATE) { manager.handleCallback(uri) }
        expectRejected(CallbackRejectionReason.INVALID_STATE) { manager.handleCallback(uri) }
        assertEquals(OAuthSessionStatus.DISCONNECTED, manager.snapshot(ConnectorCatalog.SLACK).status)
        assertTrue(transport.exchanges.isEmpty())
    }

    // ---- exchange, expiry and refresh ----------------------------------------

    @Test
    fun completeAuthorizationExchangesCodeWithPkceVerifierAndStoresGrant() = runBlocking {
        val transport = FakeTransport()
        val store = InMemoryOAuthTokenStore()
        val manager = manager(transport, config(ConnectorCatalog.LINEAR, linearClient), store = store)
        val start = manager.beginAuthorization(ConnectorCatalog.LINEAR, httpsRedirect) as OAuthStart.Ready
        val params = queryParams(start.request.authorizationUrl)
        assertEquals(OAuthSessionStatus.AUTHORIZATION_PENDING, manager.snapshot(ConnectorCatalog.LINEAR).status)
        assertFalse(manager.snapshot(ConnectorCatalog.LINEAR).connected)

        transport.onExchange = { request ->
            assertEquals("authorization_code", request.grantType)
            assertEquals(linearClient, request.clientId)
            assertEquals("https://api.linear.app/oauth/token", request.tokenEndpoint)
            assertEquals("code-xyz-123", request.code)
            assertEquals(httpsRedirect, request.redirectUri)
            val verifier = request.codeVerifier
            assertNotNull(verifier)
            assertTrue(OAuthPkce.isValidVerifier(verifier!!))
            assertEquals(params["code_challenge"], OAuthPkce.challengeS256(verifier))
            OAuthTokenResponse(
                accessToken = "access" + "-token-1",
                tokenType = "Bearer",
                refreshToken = "refresh-token-1",
                expiresInSeconds = 3600,
                refreshTokenExpiresInSeconds = 86_400,
                scopes = setOf("read"),
            )
        }
        val completion = manager.completeAuthorization(
            callback(httpsRedirect, "code" to "code-xyz-123", "state" to start.request.state)
        )
        assertTrue(completion is OAuthCompletion.Connected)
        val snapshot = (completion as OAuthCompletion.Connected).session
        assertEquals(OAuthSessionStatus.CONNECTED, snapshot.status)
        assertTrue(snapshot.connected)
        assertTrue(snapshot.refreshable)
        assertEquals(now + 3_600_000L, snapshot.expiresAtMillis)
        assertEquals(setOf("read"), snapshot.scopes)
        assertNull(snapshot.pendingAuthorizationExpiresAtMillis)
        assertEquals(1, transport.exchanges.size)
        assertTrue(store.contains(ConnectorCatalog.LINEAR))
        assertEquals("access-token-1", manager.accessToken(ConnectorCatalog.LINEAR))
        assertTrue(transport.refreshes.isEmpty())

        val grant = store.load(ConnectorCatalog.LINEAR)!!
        assertFalse(grant.toString().contains("access-token-1"))
        assertFalse(grant.toString().contains("refresh-token-1"))
        assertFalse(snapshot.toString().contains("access-token-1"))
        assertFalse(snapshot.toString().contains("refresh-token-1"))
        val response = OAuthTokenResponse("access-token-1", refreshToken = "refresh-token-1")
        assertFalse(response.toString().contains("access-token-1"))
        assertFalse(response.toString().contains("refresh-token-1"))
        assertFalse(transport.exchanges.single().toString().contains("code-xyz-123"))

        // Replaying the consumed callback cannot exchange again.
        expectRejected(CallbackRejectionReason.INVALID_STATE) {
            manager.handleCallback(callback(httpsRedirect, "code" to "code-xyz-123", "state" to start.request.state))
        }
    }

    @Test
    fun exchangeFailureAndMalformedTokenResponseLeaveSessionDisconnected() = runBlocking {
        val transport = FakeTransport()
        val store = InMemoryOAuthTokenStore()
        val manager = manager(transport, config(ConnectorCatalog.LINEAR, linearClient), store = store)

        val start = manager.beginAuthorization(ConnectorCatalog.LINEAR, httpsRedirect) as OAuthStart.Ready
        transport.onExchange = { throw OAuthTransportException("invalid_grant", "code expired", 400) }
        val uri = callback(httpsRedirect, "code" to "abc", "state" to start.request.state)
        val failure = runCatching { manager.completeAuthorization(uri) }.exceptionOrNull()
        assertTrue(failure is OAuthException.TokenExchangeFailed)
        assertEquals("invalid_grant", (failure as OAuthException.TokenExchangeFailed).error)
        assertFalse(store.contains(ConnectorCatalog.LINEAR))
        assertEquals(OAuthSessionStatus.DISCONNECTED, manager.snapshot(ConnectorCatalog.LINEAR).status)
        expectRejected(CallbackRejectionReason.INVALID_STATE) { manager.handleCallback(uri) }

        val start2 = manager.beginAuthorization(ConnectorCatalog.LINEAR, httpsRedirect) as OAuthStart.Ready
        transport.onExchange = { OAuthTokenResponse("bad token with spaces") }
        val malformed = runCatching {
            manager.completeAuthorization(callback(httpsRedirect, "code" to "abc", "state" to start2.request.state))
        }.exceptionOrNull()
        assertTrue(malformed is OAuthException.TokenExchangeFailed)
        assertEquals("invalid_token_response", (malformed as OAuthException.TokenExchangeFailed).error)

        val start3 = manager.beginAuthorization(ConnectorCatalog.LINEAR, httpsRedirect) as OAuthStart.Ready
        transport.onExchange = { OAuthTokenResponse("token-3", tokenType = "MAC") }
        val wrongType = runCatching {
            manager.completeAuthorization(callback(httpsRedirect, "code" to "abc", "state" to start3.request.state))
        }.exceptionOrNull()
        assertTrue(wrongType is OAuthException.TokenExchangeFailed)
        assertEquals("unsupported_token_type", (wrongType as OAuthException.TokenExchangeFailed).error)

        val start4 = manager.beginAuthorization(ConnectorCatalog.LINEAR, httpsRedirect) as OAuthStart.Ready
        transport.onExchange = { OAuthTokenResponse("token-4", expiresInSeconds = -5) }
        val badExpiry = runCatching {
            manager.completeAuthorization(callback(httpsRedirect, "code" to "abc", "state" to start4.request.state))
        }.exceptionOrNull()
        assertTrue(badExpiry is OAuthException.TokenExchangeFailed)
        assertEquals("invalid_token_response", (badExpiry as OAuthException.TokenExchangeFailed).error)

        assertFalse(store.contains(ConnectorCatalog.LINEAR))
        val snapshot = manager.snapshot(ConnectorCatalog.LINEAR)
        assertEquals(OAuthSessionStatus.DISCONNECTED, snapshot.status)
        assertFalse(snapshot.connected)
    }

    @Test
    fun expiredGrantRefreshesAutomaticallyWithRotatedRefreshToken() = runBlocking {
        val transport = FakeTransport()
        val store = InMemoryOAuthTokenStore()
        val clock = TestClock(now)
        val manager = manager(
            transport, config(ConnectorCatalog.LINEAR, linearClient),
            store = store, clock = { clock.value },
        )
        connectGrant(
            manager, transport, ConnectorCatalog.LINEAR, httpsRedirect,
            OAuthTokenResponse("access-1", "Bearer", "refresh-1", 120, 7200, setOf("read")),
        )

        // Outside the skew window: no refresh.
        clock.value = now + 30_000
        assertEquals("access-1", manager.accessToken(ConnectorCatalog.LINEAR))
        assertTrue(transport.refreshes.isEmpty())

        // Entering the 60s skew window triggers a proactive refresh.
        clock.value = now + 60_000
        transport.onRefresh = { request ->
            assertEquals("refresh_token", request.grantType)
            assertEquals("refresh-1", request.refreshToken)
            assertEquals(linearClient, request.clientId)
            assertEquals("https://api.linear.app/oauth/token", request.tokenEndpoint)
            OAuthTokenResponse("access-2", "Bearer", "refresh-2", 3600, null, setOf("read"))
        }
        assertEquals("access-2", manager.accessToken(ConnectorCatalog.LINEAR))
        assertEquals(1, transport.refreshes.size)
        val refreshed = store.load(ConnectorCatalog.LINEAR)!!
        assertEquals("access-2", refreshed.accessToken)
        assertEquals("refresh-2", refreshed.refreshToken)
        assertEquals(clock.value + 3_600_000L, refreshed.expiresAtMillis)
        assertEquals(OAuthSessionStatus.CONNECTED, manager.snapshot(ConnectorCatalog.LINEAR).status)

        // Past expiry the snapshot reports EXPIRED (not connected) until refreshed with the rotated token.
        clock.value += 3_600_000L
        val expired = manager.snapshot(ConnectorCatalog.LINEAR)
        assertEquals(OAuthSessionStatus.EXPIRED, expired.status)
        assertFalse(expired.connected)
        assertTrue(expired.refreshable)
        transport.onRefresh = { request ->
            assertEquals("refresh-2", request.refreshToken)
            OAuthTokenResponse("access-3", "Bearer", "refresh-3", 1800, null, setOf("read"))
        }
        assertEquals("access-3", manager.accessToken(ConnectorCatalog.LINEAR))
        assertEquals(2, transport.refreshes.size)
        assertEquals("refresh-3", store.load(ConnectorCatalog.LINEAR)!!.refreshToken)

        // A refresh response without a replacement keeps the existing refresh token.
        clock.value += 1_800_000L
        transport.onRefresh = { OAuthTokenResponse("access-4", "Bearer", null, 900, null, null) }
        assertEquals("access-4", manager.accessToken(ConnectorCatalog.LINEAR))
        val kept = store.load(ConnectorCatalog.LINEAR)!!
        assertEquals("refresh-3", kept.refreshToken)
        assertEquals(setOf("read"), kept.scopes)
    }

    @Test
    fun transientRefreshFailureKeepsGrantAndFallsBackWhileTokenStillValid() = runBlocking {
        val transport = FakeTransport()
        val store = InMemoryOAuthTokenStore()
        val clock = TestClock(now)
        val manager = manager(
            transport, config(ConnectorCatalog.LINEAR, linearClient),
            store = store, clock = { clock.value },
        )
        connectGrant(
            manager, transport, ConnectorCatalog.LINEAR, httpsRedirect,
            OAuthTokenResponse("access-1", "Bearer", "refresh-1", 120, null, setOf("read")),
        )
        clock.value = now + 70_000 // inside skew, token still valid until now + 120_000
        transport.onRefresh = { throw OAuthTransportException(null, "network_error", null, java.io.IOException("offline")) }

        assertEquals("access-1", manager.accessToken(ConnectorCatalog.LINEAR))
        assertEquals(OAuthSessionStatus.CONNECTED, manager.snapshot(ConnectorCatalog.LINEAR).status)
        assertTrue(store.contains(ConnectorCatalog.LINEAR))
        assertEquals(1, transport.refreshes.size)

        clock.value = now + 120_000 // now actually expired
        val failure = runCatching { manager.accessToken(ConnectorCatalog.LINEAR) }.exceptionOrNull()
        assertTrue(failure is OAuthException.RefreshFailed)
        assertNull((failure as OAuthException.RefreshFailed).error)
        val expired = manager.snapshot(ConnectorCatalog.LINEAR)
        assertEquals(OAuthSessionStatus.EXPIRED, expired.status)
        assertFalse(expired.connected)
        assertTrue(expired.refreshable)
        assertTrue("Grant must be kept for retry after transient failure", store.contains(ConnectorCatalog.LINEAR))

        transport.onRefresh = { OAuthTokenResponse("access-2", "Bearer", "refresh-2", 3600, null, setOf("read")) }
        assertEquals("access-2", manager.accessToken(ConnectorCatalog.LINEAR))
        assertEquals(OAuthSessionStatus.CONNECTED, manager.snapshot(ConnectorCatalog.LINEAR).status)
        assertEquals("refresh-2", store.load(ConnectorCatalog.LINEAR)!!.refreshToken)
    }

    @Test
    fun invalidGrantRefreshClearsLocalSessionAndRequiresReauthentication() = runBlocking {
        val transport = FakeTransport()
        val store = InMemoryOAuthTokenStore()
        val clock = TestClock(now)
        val manager = manager(
            transport, config(ConnectorCatalog.SLACK, slackClient),
            store = store, clock = { clock.value },
        )
        connectGrant(
            manager, transport, ConnectorCatalog.SLACK, slackRedirect,
            OAuthTokenResponse("fixture-access", "Bearer", "fixture-refresh", 60, null, setOf("channels:read")),
        )
        clock.value = now + 60_000
        transport.onRefresh = { throw OAuthTransportException("invalid_grant", "refresh token revoked", 400) }
        val failure = runCatching { manager.accessToken(ConnectorCatalog.SLACK) }.exceptionOrNull()
        assertTrue(failure is OAuthException.ReauthenticationRequired)
        assertEquals("invalid_grant", (failure as OAuthException.ReauthenticationRequired).reason)
        assertFalse(store.contains(ConnectorCatalog.SLACK))
        val snapshot = manager.snapshot(ConnectorCatalog.SLACK)
        assertEquals(OAuthSessionStatus.EXPIRED, snapshot.status)
        assertFalse(snapshot.connected)
        assertFalse(snapshot.refreshable)

        val callsBefore = transport.refreshes.size
        val again = runCatching { manager.accessToken(ConnectorCatalog.SLACK) }.exceptionOrNull()
        assertTrue(again is OAuthException.ReauthenticationRequired)
        val explicit = runCatching { manager.refreshAccessToken(ConnectorCatalog.SLACK) }.exceptionOrNull()
        assertTrue(explicit is OAuthException.ReauthenticationRequired)
        assertEquals(callsBefore, transport.refreshes.size)
    }

    @Test
    fun expiredRefreshTokenAndMissingRefreshTokenRequireReauthentication() = runBlocking {
        val transport = FakeTransport()
        val store = InMemoryOAuthTokenStore()
        val clock = TestClock(now)
        val manager = manager(
            transport, config(ConnectorCatalog.LINEAR, linearClient),
            store = store, clock = { clock.value },
        )

        // Refresh token lifetime is shorter than access token lifetime.
        connectGrant(
            manager, transport, ConnectorCatalog.LINEAR, httpsRedirect,
            OAuthTokenResponse("access-a", "Bearer", "refresh-a", 3600, 300, setOf("read")),
        )
        assertEquals(OAuthSessionStatus.CONNECTED, manager.snapshot(ConnectorCatalog.LINEAR).status)
        clock.value = now + 300_000
        val refreshableSnapshot = manager.snapshot(ConnectorCatalog.LINEAR)
        assertEquals(OAuthSessionStatus.CONNECTED, refreshableSnapshot.status)
        assertFalse(refreshableSnapshot.refreshable)

        // Force refresh at refresh-token expiry without any network call.
        val expired = runCatching { manager.refreshAccessToken(ConnectorCatalog.LINEAR) }.exceptionOrNull()
        assertTrue(expired is OAuthException.ReauthenticationRequired)
        assertEquals("refresh_token_expired", (expired as OAuthException.ReauthenticationRequired).reason)
        assertTrue(transport.refreshes.isEmpty())
        assertFalse(store.contains(ConnectorCatalog.LINEAR))
        val dead = manager.snapshot(ConnectorCatalog.LINEAR)
        assertEquals(OAuthSessionStatus.EXPIRED, dead.status)
        assertFalse(dead.connected)
        assertFalse(dead.refreshable)

        // A token without a refresh token expires into reauthentication instead of looping.
        val clock2 = TestClock(now)
        val store2 = InMemoryOAuthTokenStore()
        val manager2 = manager(
            transport, config(ConnectorCatalog.LINEAR, linearClient),
            store = store2, clock = { clock2.value },
        )
        connectGrant(
            manager2, transport, ConnectorCatalog.LINEAR, httpsRedirect,
            OAuthTokenResponse("access-b", "Bearer", null, 60, null, setOf("read")),
        )
        assertEquals("access-b", manager2.accessToken(ConnectorCatalog.LINEAR))
        clock2.value = now + 60_000
        val noRefresh = runCatching { manager2.accessToken(ConnectorCatalog.LINEAR) }.exceptionOrNull()
        assertTrue(noRefresh is OAuthException.ReauthenticationRequired)
        assertEquals("no_refresh_token", (noRefresh as OAuthException.ReauthenticationRequired).reason)
        assertFalse(store2.contains(ConnectorCatalog.LINEAR))
        val dead2 = manager2.snapshot(ConnectorCatalog.LINEAR)
        assertEquals(OAuthSessionStatus.EXPIRED, dead2.status)
        assertFalse(dead2.connected)
        assertFalse(dead2.refreshable)
    }

    @Test
    fun concurrentAccessTokenCallsShareOneRefreshRequest() = runBlocking {
        val transport = FakeTransport()
        val store = InMemoryOAuthTokenStore()
        val clock = TestClock(now)
        val manager = manager(
            transport, config(ConnectorCatalog.LINEAR, linearClient),
            store = store, clock = { clock.value },
        )
        connectGrant(
            manager, transport, ConnectorCatalog.LINEAR, httpsRedirect,
            OAuthTokenResponse("access-1", "Bearer", "refresh-1", 60, null, setOf("read")),
        )
        clock.value = now + 60_000
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        transport.onRefresh = {
            started.complete(Unit)
            release.await()
            OAuthTokenResponse("access-2", "Bearer", "refresh-2", 3600, null, setOf("read"))
        }
        val first = async { manager.accessToken(ConnectorCatalog.LINEAR) }
        started.await()
        val second = async { manager.accessToken(ConnectorCatalog.LINEAR) }
        kotlinx.coroutines.yield()
        assertEquals(OAuthSessionStatus.REFRESHING, manager.snapshot(ConnectorCatalog.LINEAR).status)
        release.complete(Unit)
        assertEquals("access-2", first.await())
        assertEquals("access-2", second.await())
        assertEquals(1, transport.refreshes.size)
        assertEquals("refresh-2", store.load(ConnectorCatalog.LINEAR)!!.refreshToken)
        assertEquals(OAuthSessionStatus.CONNECTED, manager.snapshot(ConnectorCatalog.LINEAR).status)
    }

    // ---- disconnect -----------------------------------------------------------

    @Test
    fun disconnectClearsLocalSessionPendingStateAndRevokesRemotely() = runBlocking {
        val transport = FakeTransport()
        val store = InMemoryOAuthTokenStore()
        val clock = TestClock(now)
        val manager = manager(
            transport, config(ConnectorCatalog.LINEAR, linearClient),
            store = store, clock = { clock.value },
        )
        connectGrant(
            manager, transport, ConnectorCatalog.LINEAR, httpsRedirect,
            OAuthTokenResponse("access-1", "Bearer", "refresh-1", 3600, null, setOf("read")),
        )
        val pending = manager.beginAuthorization(ConnectorCatalog.LINEAR, httpsRedirect) as OAuthStart.Ready
        assertEquals(OAuthSessionStatus.AUTHORIZATION_PENDING, manager.snapshot(ConnectorCatalog.LINEAR).status)

        val result = manager.disconnect(ConnectorCatalog.LINEAR)
        assertEquals(ConnectorCatalog.LINEAR, result.connectorId)
        assertEquals(OAuthSessionStatus.DISCONNECTED, result.status)
        assertTrue(result.localSessionCleared)
        assertEquals(1, result.pendingAuthorizationsCleared)
        assertEquals(RemoteRevocationOutcome.REVOKED, result.remoteRevocation)
        val revoke = transport.revocations.single()
        assertEquals("refresh-1", revoke.token)
        assertEquals("refresh_token", revoke.tokenTypeHint)
        assertEquals("https://api.linear.app/oauth/revoke", revoke.revocationEndpoint)
        assertEquals(linearClient, revoke.clientId)
        assertEquals(ConnectorCatalog.LINEAR, revoke.connectorId)

        assertFalse(store.contains(ConnectorCatalog.LINEAR))
        val snapshot = manager.snapshot(ConnectorCatalog.LINEAR)
        assertEquals(OAuthSessionStatus.DISCONNECTED, snapshot.status)
        assertFalse(snapshot.connected)
        assertFalse(snapshot.refreshable)
        assertNull(snapshot.pendingAuthorizationExpiresAtMillis)
        assertTrue(
            runCatching { manager.accessToken(ConnectorCatalog.LINEAR) }.exceptionOrNull()
                is OAuthException.NotConnected
        )
        val refreshCalls = transport.refreshes.size
        assertTrue(
            runCatching { manager.refreshAccessToken(ConnectorCatalog.LINEAR) }.exceptionOrNull()
                is OAuthException.NotConnected
        )
        assertEquals(refreshCalls, transport.refreshes.size)

        expectRejected(CallbackRejectionReason.INVALID_STATE) {
            manager.handleCallback(callback(httpsRedirect, "code" to "late", "state" to pending.request.state))
        }
        val again = manager.disconnect(ConnectorCatalog.LINEAR)
        assertTrue(again.localSessionCleared)
        assertEquals(0, again.pendingAuthorizationsCleared)
        assertEquals(RemoteRevocationOutcome.NO_SESSION, again.remoteRevocation)
        assertEquals(1, transport.revocations.size)
    }

    @Test
    fun disconnectClearsLocallyEvenWhenRemoteRevocationFailsOrIsUnavailable() = runBlocking {
        val transport = FakeTransport()
        val slackStore = InMemoryOAuthTokenStore()
        val slack = manager(transport, config(ConnectorCatalog.SLACK, slackClient), store = slackStore)
        connectGrant(
            slack, transport, ConnectorCatalog.SLACK, slackRedirect,
            OAuthTokenResponse("fixture-access", "Bearer", "fixture-refresh", 3600, null, setOf("channels:read")),
        )
        transport.onRevoke = { throw java.io.IOException("network down") }
        val failed = slack.disconnect(ConnectorCatalog.SLACK)
        assertTrue(failed.localSessionCleared)
        assertEquals(RemoteRevocationOutcome.FAILED, failed.remoteRevocation)
        assertFalse(slackStore.contains(ConnectorCatalog.SLACK))
        assertEquals(OAuthSessionStatus.DISCONNECTED, slack.snapshot(ConnectorCatalog.SLACK).status)

        // Feishu via broker has no revocation endpoint; local cleanup is still complete.
        val feishuTransport = FakeTransport()
        val feishuStore = InMemoryOAuthTokenStore()
        val feishu = manager(
            feishuTransport,
            config(ConnectorCatalog.FEISHU, "cli_a1b2c3d4e5f6g7h8", broker = true),
            store = feishuStore,
        )
        connectGrant(
            feishu, feishuTransport, ConnectorCatalog.FEISHU, httpsRedirect,
            OAuthTokenResponse("u-access", "Bearer", "u-refresh", 7200, null, setOf("im:message:readonly")),
        )
        val result = feishu.disconnect(ConnectorCatalog.FEISHU)
        assertTrue(result.localSessionCleared)
        assertEquals(RemoteRevocationOutcome.NOT_APPLICABLE, result.remoteRevocation)
        assertTrue(feishuTransport.revocations.isEmpty())
        assertFalse(feishuStore.contains(ConnectorCatalog.FEISHU))
        assertTrue(
            runCatching { feishu.accessToken(ConnectorCatalog.FEISHU) }.exceptionOrNull()
                is OAuthException.NotConnected
        )
    }

    @Test
    fun disconnectDuringInFlightRefreshDiscardsLateTokenResponse() = runBlocking {
        val transport = FakeTransport()
        val store = InMemoryOAuthTokenStore()
        val clock = TestClock(now)
        val manager = manager(
            transport, config(ConnectorCatalog.LINEAR, linearClient),
            store = store, clock = { clock.value },
        )
        connectGrant(
            manager, transport, ConnectorCatalog.LINEAR, httpsRedirect,
            OAuthTokenResponse("access-1", "Bearer", "refresh-1", 60, null, setOf("read")),
        )
        clock.value = now + 60_000
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        transport.onRefresh = {
            started.complete(Unit)
            release.await()
            OAuthTokenResponse("access-late", "Bearer", "refresh-late", 3600, null, setOf("read"))
        }
        val refreshing = async { runCatching { manager.accessToken(ConnectorCatalog.LINEAR) } }
        started.await()
        assertEquals(OAuthSessionStatus.REFRESHING, manager.snapshot(ConnectorCatalog.LINEAR).status)

        val disconnected = manager.disconnect(ConnectorCatalog.LINEAR)
        assertTrue(disconnected.localSessionCleared)
        assertEquals(OAuthSessionStatus.DISCONNECTED, manager.snapshot(ConnectorCatalog.LINEAR).status)
        assertFalse(store.contains(ConnectorCatalog.LINEAR))

        release.complete(Unit)
        val outcome = refreshing.await()
        assertTrue(outcome.exceptionOrNull() is OAuthException.StaleSession)
        assertEquals(OAuthSessionStatus.DISCONNECTED, manager.snapshot(ConnectorCatalog.LINEAR).status)
        assertFalse("Late refresh response must not be stored", store.contains(ConnectorCatalog.LINEAR))
        assertTrue(
            runCatching { manager.accessToken(ConnectorCatalog.LINEAR) }.exceptionOrNull()
                is OAuthException.NotConnected
        )
    }

    @Test
    fun storeClearFailureStillRevokesRuntimeSession() = runBlocking {
        val transport = FakeTransport()
        val failingStore = object : OAuthTokenStore {
            private var grant: OAuthTokenGrant? = null
            override fun load(connectorId: String): OAuthTokenGrant? = grant
            override fun save(connectorId: String, grant: OAuthTokenGrant) { this.grant = grant }
            override fun clear(connectorId: String) { throw IllegalStateException("disk locked") }
        }
        val manager = manager(transport, config(ConnectorCatalog.LINEAR, linearClient), store = failingStore)
        connectGrant(
            manager, transport, ConnectorCatalog.LINEAR, httpsRedirect,
            OAuthTokenResponse("access-1", "Bearer", "refresh-1", 3600, null, setOf("read")),
        )
        val result = manager.disconnect(ConnectorCatalog.LINEAR)
        assertFalse(result.localSessionCleared)
        assertEquals(RemoteRevocationOutcome.REVOKED, result.remoteRevocation)
        val snapshot = manager.snapshot(ConnectorCatalog.LINEAR)
        assertEquals(OAuthSessionStatus.DISCONNECTED, snapshot.status)
        assertFalse(snapshot.connected)
        assertTrue(
            runCatching { manager.accessToken(ConnectorCatalog.LINEAR) }.exceptionOrNull()
                is OAuthException.NotConnected
        )
    }

    @Test
    fun httpTransportRejectsBrokerOnlyConnectorsBeforeAnyNetworkRequest() = runBlocking {
        val transport = OAuthHttpTokenTransport(OkHttpClient())
        val exchange = runCatching {
            transport.exchange(
                OAuthTokenRequest(
                    connectorId = ConnectorCatalog.FEISHU,
                    clientId = "cli_a1b2c3d4e5f6g7h8",
                    grantType = "authorization_code",
                    tokenEndpoint = ConnectorCatalog.feishu.tokenEndpoint,
                    code = "abc",
                    codeVerifier = OAuthPkce.generateVerifier(),
                    redirectUri = httpsRedirect,
                )
            )
        }.exceptionOrNull()
        assertTrue(exchange is OAuthTransportException)
        assertEquals("broker_required", (exchange as OAuthTransportException).error)

        val notion = runCatching {
            transport.refresh(
                OAuthTokenRequest(
                    connectorId = ConnectorCatalog.NOTION,
                    clientId = "notion-client-123456",
                    grantType = "refresh_token",
                    tokenEndpoint = ConnectorCatalog.notion.tokenEndpoint,
                    refreshToken = "refresh",
                )
            )
        }.exceptionOrNull()
        assertTrue(notion is OAuthTransportException)
        assertEquals("broker_required", (notion as OAuthTransportException).error)

        val wechat = runCatching {
            transport.exchange(
                OAuthTokenRequest(
                    connectorId = ConnectorCatalog.WECHAT_OPEN,
                    clientId = "wx1234567890abcdef",
                    grantType = "authorization_code",
                    tokenEndpoint = ConnectorCatalog.wechatOpen.tokenEndpoint,
                    code = "abc",
                    codeVerifier = OAuthPkce.generateVerifier(),
                    redirectUri = httpsRedirect,
                )
            )
        }.exceptionOrNull()
        assertTrue(wechat is OAuthTransportException)
        assertEquals("broker_required", (wechat as OAuthTransportException).error)
    }
}
