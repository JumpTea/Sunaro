// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.CoreSettings
import io.sunaro.app.core.brain.*
import io.sunaro.app.core.letters.LetterTarget
import io.sunaro.app.core.store.CoreJson
import io.sunaro.app.core.store.SecretStore
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList

class DeepSeekSessionTest {
    private val chatRequest = BrainRequest(listOf(ChatTurn(ChatRole.USER, "private prompt")), homeText = true)
    private val delta = """data: {"type":"content_block_delta","delta":{"type":"text_delta","text":"hello"}}"""
    private val warnings = CopyOnWriteArrayList<String>()

    private fun chat(code: Int = 200, body: () -> String): DeepSeekChat {
        val transport = DeepSeekBrowser.streamClient.newBuilder().addInterceptor { chain ->
            check(chain.request().url.encodedPath == "/anthropic/v1/messages")
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(code).message("private response").body(body().toResponseBody()).build()
        }.build()
        return DeepSeekChat(Fixture().apply { stored = "test-grant" }, transport, { warnings.add(it) })
    }

    @Test fun onlyChatUsesAnIdleDeadline() {
        assertEquals(25_000, DeepSeekBrowser.client.callTimeoutMillis)
        with(DeepSeekBrowser.streamClient) {
            assertEquals(0, callTimeoutMillis)
            assertEquals(15_000, connectTimeoutMillis)
            assertEquals(60_000, readTimeoutMillis)
            assertFalse(retryOnConnectionFailure || followRedirects)
        }
    }

    @Test fun accountEnqueueAndEofCompleteExactlyOnceAfterText() = runBlocking {
        for (ending in listOf("", "\n", "\r\n\r\ndata: {\"type\":\"message_stop\"}\n\n")) {
            var calls = 0
            val provider = chat { calls++; ": ping\n\n$delta$ending" }
            val chunks = withContext(ProfileDispatch(LetterTarget.ACCOUNT) { submit -> submit(); submit() }) {
                provider.stream(chatRequest).toList()
            }
            assertEquals(listOf(BrainChunk.Token("hello"), BrainChunk.Done), chunks)
            assertEquals(1, calls)
        }
        assertTrue(warnings.isEmpty())
        for (empty in listOf("", ": ping\n", "data: {\"type\":\"message_stop\"}\n")) {
            assertTrue(chat { empty }.stream(chatRequest).toList().single() is BrainChunk.Error)
        }
        val failed = chat { "$delta\ndata: {\"type\":\"error\"}\n" }.stream(chatRequest).toList()
        assertTrue(failed.last() is BrainChunk.Error && BrainChunk.Done !in failed)
    }

    @Test fun staleGrantIsNotANetworkErrorAndCancellationPropagates() = runBlocking {
        val provider = chat { error("must not enqueue") }
        val denied = withContext(ProfileDispatch(LetterTarget.ACCOUNT) { }) { provider.stream(chatRequest).toList() }
        assertEquals(BrainChunk.Error("当前状态已变化，请重新发送"), denied.single())
        warnings.clear()
        try {
            withContext(ProfileDispatch(LetterTarget.ACCOUNT) { throw CancellationException("cancelled") }) {
                provider.stream(chatRequest).toList()
            }
            fail("Cancellation converted to an error chunk")
        } catch (_: CancellationException) {
            assertTrue(warnings.isEmpty())
        }
    }

    @Test fun transportDiagnosticsNeverEchoExceptionBodiesOrGrants() = runBlocking {
        for ((exception, expected) in listOf(
            SocketTimeoutException("private prompt") to "DeepSeek 响应超时，请稍后重试",
            UnknownHostException("private prompt") to "无法连接 DeepSeek 服务，请检查网络",
            IOException("private prompt") to "DeepSeek 回复中断，请重试"
        )) {
            val result = chat { throw exception }.stream(chatRequest).toList()
            assertEquals(BrainChunk.Error(expected), result.single())
            assertEquals("DeepSeek stream failed: ${exception.javaClass.simpleName}", warnings.last())
        }
        for (code in listOf(400, 401, 403, 429, 503)) {
            val type = if (code == 400) "invalid_request_error" else "private prompt"
            val provider = chat(code) { """{"error":{"type":"$type","message":"private prompt test-grant"}}""" }
            val failure = provider.stream(chatRequest).toList().single() as BrainChunk.Error
            assertEquals(code != 401, provider.isReady())
            assertTrue(warnings.last().startsWith("DeepSeek HTTP $code: "))
            if (code == 400) assertTrue(warnings.last().endsWith("invalid_request_error"))
            assertFalse("private" in failure.message || "test-grant" in failure.message)
        }
        assertTrue(warnings.none { "private" in it || "test-grant" in it })
    }

    /** All Platform calls stop at the application interceptor. Only the callback uses a socket. */
    private class Fixture : AccountCredentials {
        var stored: String? = null
        var writes = 0
        var storeOk = true
        var clearOk = true
        var resets = 0
        var canceledCalls = 0
        var catalog = """{"data":[null,{"id":"deepseek-flash","client_requirements":null}]}"""
        var completion = "https://platform.deepseek.com/dsh/authorized"
        var responseStatus = 200
        var logoutStatus = 200
        var logoutBody = reply("{}")
        var onExchange: () -> Unit = {}
        var lifetime = 15.0
        val requests = CopyOnWriteArrayList<Request>()
        private lateinit var redirect: String
        private lateinit var state: String
        private lateinit var challenge: String

        override fun read() = stored
        override fun save(value: String): Boolean {
            writes++
            if (storeOk) stored = value
            return storeOk
        }
        override fun clear(): Boolean {
            if (clearOk) stored = null
            return clearOk
        }

        private fun reply(data: String) = """{"code":0,"data":{"biz_code":0,"biz_data":$data}}"""

        private val client = DeepSeekBrowser.client.newBuilder().addInterceptor { chain ->
            val request = chain.request()
            requests.add(request)
            val payload = request.body?.let {
                CoreJson.parseToJsonElement(Buffer().apply { it.writeTo(this) }.readUtf8()).jsonObject
            }
            fun field(name: String) = requireNotNull(payload).getValue(name).jsonPrimitive.content
            val path = request.url.encodedPath.substringAfterLast('/')
            val response = when (path) {
                "auth_init" -> {
                    redirect = field("redirect_uri")
                    state = field("state")
                    challenge = field("code_challenge")
                    require(field("code_challenge_method") == "S256")
                    reply("""{"authorize_id":"sample","authorize_url":"https://platform.deepseek.com/dsh/authorize","expires_in":$lifetime}""")
                }
                "auth_exchange" -> {
                    require(field("redirect_uri") == redirect && field("code") == "sample")
                    val digest = MessageDigest.getInstance("SHA-256").digest(field("code_verifier").toByteArray())
                    require(Base64.getUrlEncoder().withoutPadding().encodeToString(digest) == challenge)
                    onExchange()
                    reply("""{"token":"sample_grant","authorized_url":"$completion"}""")
                }
                "models" -> catalog
                "auth_cancel" -> reply("{}")
                "logout" -> logoutBody
                else -> error("Unexpected request")
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(if (path == "logout") logoutStatus else responseStatus)
                .message("fixture").body(response.toResponseBody()).build()
        }.build()

        fun session() = DeepSeekSession(this, { resets++ }, { canceledCalls++ }) { client }

        fun browser(scope: CoroutineScope, login: DeepSeekSession, deny: Boolean = false): Deferred<String> {
            val opened = CompletableDeferred<Unit>()
            val page = scope.async(Dispatchers.IO) {
                withTimeout(4000) { opened.await() }
                require(redirect.startsWith("http://127.0.0.1:"))
                val query = if (deny) "error=access_denied" else "code=sample"
                val socket = URL("$redirect?state=$state&$query").openConnection(Proxy.NO_PROXY) as HttpURLConnection
                socket.connectTimeout = 1500
                socket.readTimeout = 2000
                try {
                    require(socket.responseCode == 200)
                    require(socket.getHeaderField("Referrer-Policy") == "no-referrer")
                    require(socket.getHeaderField("Cache-Control") == "no-store")
                    socket.inputStream.bufferedReader().use { it.readText() }
                } finally { socket.disconnect() }
            }
            require(login.connect(scope, "<p>return</p>") { opened.complete(Unit) })
            return page
        }
    }

    private suspend fun DeepSeekSession.awaitIdle() = withTimeout(5000) { state.first { !it.working } }

    @Test fun browserLoginWorksInEveryBuildAndPersistsOnlyTheGrant() = runBlocking {
        val fixture = Fixture()
        val login = fixture.session()
        val page = fixture.browser(this, login)
        assertEquals(LoginState.IDLE, login.awaitIdle())
        assertEquals("<p>return</p>", page.await())
        assertEquals(1, fixture.writes)
        assertTrue(login.signedIn.value)
        assertTrue(fixture.session().signedIn.value)
        assertEquals(3, fixture.requests.size)
        fixture.requests.forEach { request ->
            assertTrue(request.header("User-Agent")?.startsWith("Sunaro/") == true)
            assertNull(request.header("Authorization"))
            assertEquals(if (request.url.encodedPath == "/models") "sample_grant" else null, request.header("x-dsh-auth-token"))
        }
        assertFalse(login.connect(this, "") { fail() })
        val old = login.generation
        fixture.logoutStatus = 503
        assertTrue(login.disconnect(this))
        assertEquals(LoginState.REMOTE_UNCONFIRMED, login.awaitIdle())
        assertFalse(fixture.session().signedIn.value)
        assertEquals(2, fixture.resets)
        assertEquals(1, fixture.canceledCalls)
        assertNull(login.current(old))

        fixture.browser(this, login).await()
        assertEquals(LoginState.IDLE, login.awaitIdle())
        login.expire(old)
        assertTrue(login.signedIn.value)
        login.expire(login.generation)
        assertEquals(LoginState.EXPIRED, login.state.value)
        assertFalse(login.signedIn.value)
        assertNull(fixture.stored)
    }

    @Test fun noGrantAfterDenialBadCompletionUnsupportedCatalogOrWriteFailure() = runBlocking {
        for (error in listOf(LoginState.DENIED, LoginState.PLATFORM_ERROR,
            LoginState.MODEL_UNAVAILABLE, LoginState.STORAGE_ERROR)) {
            val fixture = Fixture().apply {
                if (error == LoginState.PLATFORM_ERROR) completion = "https://example.invalid/dsh/authorized"
                if (error == LoginState.MODEL_UNAVAILABLE) catalog = """{"data":[]}"""
                if (error == LoginState.STORAGE_ERROR) storeOk = false
            }
            val login = fixture.session()
            fixture.browser(this, login, error == LoginState.DENIED).await()
            assertEquals(error, login.awaitIdle())
            assertNull(fixture.stored)
            assertFalse(login.signedIn.value)
            assertEquals(if (error == LoginState.DENIED) "auth_cancel" else "logout",
                fixture.requests.last().url.encodedPath.substringAfterLast('/'))
            assertTrue(fixture.requests.none { it.url.host.endsWith("invalid") })
        }
    }

    @Test fun duplicateTapCancelTimeoutAndRateLimitDoNotTriggerAdditionalAttempts() = runBlocking {
        val fixture = Fixture()
        val login = fixture.session()
        val started = CompletableDeferred<Unit>()
        login.connect(this, "") { started.complete(Unit) }
        withTimeout(4000) { started.await() }
        assertFalse(login.connect(this, "") { fail() })
        login.cancel()
        assertEquals(LoginState.IDLE, login.awaitIdle())
        assertEquals(listOf("auth_init", "auth_cancel"), fixture.requests.map { it.url.encodedPath.substringAfterLast('/') })
        fixture.lifetime = 0.2
        login.connect(this, "") {}
        assertEquals(LoginState.TIMED_OUT, login.awaitIdle())
        fixture.responseStatus = 429
        login.connect(this, "") { fail() }
        assertEquals(LoginState.BUSY, login.awaitIdle())
        assertEquals(3, fixture.requests.count { it.url.encodedPath.endsWith("auth_init") })
        assertEquals(0, fixture.writes)
    }

    @Test fun cancelAsPlatformIssuesGrantRevokesItWithoutSavingOrVerifying() = runBlocking {
        val fixture = Fixture()
        val login = fixture.session()
        fixture.onExchange = { login.cancel() }
        fixture.browser(this, login).await()
        assertEquals(LoginState.IDLE, login.awaitIdle())
        assertEquals(0, fixture.writes)
        assertFalse(login.signedIn.value)
        assertEquals(listOf("auth_init", "auth_exchange", "logout"),
            fixture.requests.map { it.url.encodedPath.substringAfterLast('/') })
        assertEquals("sample_grant", fixture.requests.last().header("x-dsh-auth-token"))
    }

    @Test fun rejectedLogoutDoesNotReportSuccessfulRevocation() = runBlocking {
        val fixture = Fixture().apply {
            stored = "sample_grant"
            logoutBody = """{"code":0,"data":{"biz_code":123}}"""
        }
        val login = fixture.session()
        assertTrue(login.disconnect(this))
        assertEquals(LoginState.REMOTE_UNCONFIRMED, login.awaitIdle())
        assertFalse(login.signedIn.value)
        assertNull(fixture.stored)
    }

    @Test fun localFailureIsDistinctFromRemoteFailureAndRetryable() = runBlocking {
        val fixture = Fixture().apply { stored = "sample_grant"; clearOk = false }
        val login = fixture.session()
        assertTrue(login.disconnect(this))
        assertEquals(LoginState.REMOVAL_FAILED, login.awaitIdle())
        assertFalse(login.signedIn.value)
        assertFalse(login.connect(this, "") { fail() })
        fixture.clearOk = true
        assertTrue(login.disconnect(this))
        assertEquals(LoginState.SIGNED_OUT, login.awaitIdle())
        assertNull(fixture.stored)
    }

    @Test fun credentialReadsRejectConcurrentServiceChangesAndCrossOriginFallback() {
        val original = BrainConfig(DeepSeekAccount.ENDPOINT, VisionTarget.FLASH)
        val other = BrainConfig("https://model.example.invalid/v1", "fixture")
        var primary = original
        var vision = other
        val racedPrimary = apiCredentials({ primary }, null) {
            primary = other
            "replacement"
        }
        assertEquals("", racedPrimary.second)
        primary = original
        val racedVision = apiCredentials({ primary }, { vision }) {
            vision = original
            "replacement"
        }
        assertEquals("", racedVision.second)
        val fallback: (String) -> String? = { if (it == SecretStore.KEY_BRAIN_API) "fixture" else null }
        assertEquals("", apiCredentials({ primary }, { other }, fallback).second)
        assertEquals("fixture", apiCredentials({ primary }, { BrainConfig() }, fallback).second)
        assertEquals("dedicated", apiCredentials({ primary }, { other }) { "dedicated" }.second)
        assertEquals("", apiCredentials({ other.copy(endpoint = "http://model.example.invalid") }, null, fallback).second)
    }

    @Test fun manualConfigurationNeverCarriesAnotherServicesKey() {
        val old = CoreSettings(brain = BrainConfig("https://example.invalid/v1", "old"))
        val next = BrainConfig(DeepSeekAccount.ENDPOINT, VisionTarget.FLASH)
        assertEquals(ApiChange.KEY_CONFLICT, ApiChange.inspect(old, next, true, false))
        assertEquals(ApiChange.VISION_CONFLICT, ApiChange.inspect(old, next, false, true))
        assertEquals(ApiChange.OK, ApiChange.inspect(old.copy(visionBrain = old.brain), next, false, true))
        assertEquals(ApiChange.OK, ApiChange.inspect(old, old.brain.copy(model = "next"), true, true))
        assertEquals(ApiChange.INVALID, ApiChange.inspect(old, next.copy(endpoint = "https://name@example.invalid"), false, false))
        assertEquals(ApiChange.INVALID, ApiChange.inspect(old, next.copy(endpoint = "http://example.invalid"), true, false))
        assertEquals(ApiChange.INVALID, ApiChange.inspect(old, next.copy(model = ""), false, false))
    }
}
