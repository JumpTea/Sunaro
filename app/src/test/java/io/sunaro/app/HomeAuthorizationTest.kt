// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.brain.BrowserSignIn
import io.sunaro.app.core.store.JsonStore
import io.sunaro.app.core.world.*
import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Base64

class HomeAuthorizationTest {
    private val home = HomeAssistantConfig(true, "https://example.org:8123")
    private val grant = HomeGrant(home.baseUrl, "http://127.0.0.1:17444/sunaro", "sample", "short", 2000L)

    @Test fun replacingAManualTokenChecksOnlyTheSelectedHttpsOriginAndAcceptsOnlyTheApiResponse() = runBlocking {
        var calls = 0
        var status = 200
        var reply = """{"message":"API running."}"""
        val client = HomeAuthorization.client.newBuilder().addInterceptor { chain ->
            val request = chain.request()
            calls++
            require(request.method == "GET" && request.url.toString() == home.baseUrl + "/api/")
            require(request.header("Authorization") == "Bearer sample")
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(status).message("Result").header("Location", "https://other.example.org")
                .body(reply.toResponseBody()).build()
        }.build()
        val provider = HomeAuthorization(home.baseUrl, client)
        provider.checkReplacement("sample") { true }
        assertEquals(1, calls)
        suspend fun failure(current: Boolean = true) =
            (runCatching { provider.checkReplacement("sample") { current } }.exceptionOrNull() as DiscoveryFailure).issue
        assertEquals(DiscoveryIssue.CONNECTION, failure(current = false))
        assertEquals(1, calls)
        reply = "<html>Login required</html>"
        assertEquals(DiscoveryIssue.RESPONSE, failure())
        status = 302
        assertEquals(DiscoveryIssue.ADDRESS, failure())
        status = 401
        assertEquals(DiscoveryIssue.ACCESS, failure())
        status = 503
        assertEquals(DiscoveryIssue.SERVER, failure())
        assertEquals(5, calls)
    }

    @Test fun cancellationAfterExchangeRevokesTheUnsavedGrantOnce() = runBlocking {
        val paths = mutableListOf<String>()
        val http = HomeAuthorization.client.newBuilder().addInterceptor { chain ->
            val request = chain.request()
            paths.add(request.url.encodedPath)
            val reply = when (request.url.encodedPath) {
                "/auth/token" ->
                    """{"access_token":"short","refresh_token":"sample","token_type":"Bearer","expires_in":1800}"""
                "/auth/revoke" -> {
                    require((request.body as FormBody).value(0) == "sample")
                    ""
                }
                else -> error("unexpected operation")
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(reply.toResponseBody()).build()
        }.build()
        val provider = HomeAuthorization(home.baseUrl, http)
        val callback = "http://127.0.0.1:17444/oauth/callback"
        provider.begin(callback, "state", "challenge")
        provider.exchange(callback, "code", "verifier")
        provider.cancel("verifier")
        provider.cancel("verifier")
        assertEquals(listOf("/auth/token", "/auth/revoke"), paths)
    }

    @Test fun failedReplacementPreservesTheSavedGrantAndDisconnectAttemptsBothSlots() {
        val store = JsonStore(Files.createTempDirectory("home-link").toFile())
        val repo = WorldConfigRepository(store)
        val vault = mutableMapOf<String, String>()
        assertTrue(repo.saveHomeAssistant(true, home.baseUrl, { vault[it] = grant.sealInput(); true }))
        val active = repo.current().homeAssistant
        val light = PhysicalNode("light.desk", "ha", WorldProtocol.HOME_ASSISTANT, NodeKind.LIGHT,
            "Desk", mapOf("state" to "off"), active.connection)
        assertTrue(repo.saveDefaultLamp(light, listOf(light)))
        assertFalse(repo.saveHomeAssistant(true, "https://other.example.org", { false }, expected = active))
        assertSame(active, repo.current().homeAssistant)
        assertEquals(grant.sealInput(), vault[active.slot])
        assertEquals(DefaultLamp(light.id, light.name), WorldConfigRepository(store).current().defaultLamp)
        val attempts = mutableSetOf<String>()
        assertFalse(repo.disconnectHome(active) { attempts.add(it); it != active.slot })
        assertEquals(2, attempts.size)
        assertFalse(repo.stillCurrent(active))
        val restarted = WorldConfigRepository(store).current()
        assertFalse(restarted.homeAssistant.enabled)
        assertNull(restarted.defaultLamp)
    }

    @Test fun browserUsesS256AndSameClientForRefreshAndRevoke() = runBlocking {
        var challenge = ""
        var id = ""
        val paths = mutableListOf<String>()
        val http = HomeAuthorization.client.newBuilder().addInterceptor { chain ->
            val request = chain.request()
            require(request.url.host == "example.org" && request.url.port == 8123 && request.url.isHttps)
            val form = request.body as FormBody
            val fields = (0 until form.size).associate { form.name(it) to form.value(it) }
            paths.add(request.url.encodedPath)
            val reply = when (fields["grant_type"]) {
                "authorization_code" -> {
                    require(fields["client_id"] == id && fields["code"] == "example")
                    val hash = MessageDigest.getInstance("SHA-256").digest(fields.getValue("code_verifier").toByteArray())
                    require(Base64.getUrlEncoder().withoutPadding().encodeToString(hash) == challenge)
                    """{"access_token":"short","refresh_token":"sample","token_type":"Bearer","expires_in":1800}"""
                }
                "refresh_token" -> {
                    require(fields["client_id"] == id && fields["refresh_token"] == "sample")
                    """{"access_token":"renewed","token_type":"Bearer","expires_in":1800}"""
                }
                else -> {
                    require(fields["token"] == "sample")
                    ""
                }
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(reply.toResponseBody()).build()
        }.build()
        val provider = HomeAuthorization(home.baseUrl, http) { 1000L }
        val result = BrowserSignIn("return").signIn(provider, timeoutMs = 8000) { url ->
            check(url.encodedPath == "/auth/authorize" && url.queryParameter("code_challenge_method") == "S256")
            val callback = requireNotNull(url.queryParameter("redirect_uri"))
            id = requireNotNull(url.queryParameter("client_id"))
            require(callback.substringBefore("/oauth/") == id.removeSuffix("/sunaro"))
            challenge = requireNotNull(url.queryParameter("code_challenge"))
            val state = requireNotNull(url.queryParameter("state"))
            launch(Dispatchers.IO) {
                val connection = URL("$callback?state=$state&code=example").openConnection() as HttpURLConnection
                connection.readTimeout = 5000
                try {
                    assertEquals("return", connection.inputStream.bufferedReader().use { it.readText() })
                } finally { connection.disconnect() }
            }
        }
        assertEquals("short", result.access)
        assertEquals(1_801_000L, result.expires)
        val renewed = provider.renew(result)
        assertEquals("renewed", renewed.access)
        assertTrue(provider.revoke(renewed))
        assertEquals(listOf("/auth/token", "/auth/token", "/auth/revoke"), paths)
    }

    @Test fun manualAndBrowserSecretsCannotCrossHostsOrConnectionChanges() = runBlocking {
        val encoded = grant.sealInput()
        assertNull(HomeGrant.parse(encoded, "https://other.example.org"))
        assertFalse(HomeGrant.validToken(encoded))
        val manual = HomeAccess({ true }, { "manually-pasted" }, { fail() })
        assertEquals("manually-pasted", manual.token(home))
        var active = true
        val session = HomeAccess({ active }, { encoded }, { fail() }, {
            active = false
            grant
        }, { 3000L })
        assertNull(session.token(home))
    }

    @Test fun overlappingReadsRefreshOnceAndRejectAnExpiredGrant() = runBlocking {
        var requests = 0
        val saved = grant.sealInput()
        val session = HomeAccess({ true }, { saved }, { fail() }, {
            requests++
            yield()
            HomeGrant(home.baseUrl, it.clientId, it.refresh, "fresh", 90_000L)
        }, { 3000L })
        assertEquals(listOf("fresh", "fresh"), listOf(async { session.token(home) }, async { session.token(home) }).awaitAll())
        assertEquals(1, requests)
        var disabled = false
        val expired = HomeAccess({ true }, { saved }, { disabled = true },
            { throw DiscoveryFailure(DiscoveryIssue.ACCESS) }, { 3000L })
        assertTrue(runCatching { expired.token(home) }.isFailure)
        assertTrue(disabled)
    }
}
