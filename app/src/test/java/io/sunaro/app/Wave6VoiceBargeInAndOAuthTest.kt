// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.brain.*
import io.sunaro.app.core.connectors.HubApp
import io.sunaro.app.core.connectors.NimConnectorHub
import io.sunaro.app.core.connectors.oauth.*
import io.sunaro.app.core.store.CoreJson
import io.sunaro.app.core.store.JsonStore
import io.sunaro.app.core.voice.*
import io.sunaro.app.ui.letters.launchConnectorAuthorization
import java.io.File
import java.net.Socket
import java.net.URI
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.jsonObject
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class Wave6VoiceBargeInAndOAuthTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun noiseFloorTracksQuietFramesAndSpeechSurvivesTwoSoftFrames() {
        val detector = BargeInDetector()
        repeat(30) { assertFalse(detector.accept(560f, 640)) }
        repeat(12) { assertFalse(detector.accept(1100f, 640)) }
        repeat(45) { assertFalse(detector.accept(90f, 640)) }
        repeat(3) { assertFalse(detector.accept(890f, 640)) }
        repeat(2) { assertFalse(detector.accept(240f, 640)) }
        assertFalse(detector.accept(830f, 640))
        assertTrue(detector.accept(880f, 320))
        assertFalse(detector.accept(50f, 1281))
        assertFalse(detector.accept(Float.NaN, Int.MAX_VALUE))
    }

    @Test fun interruptionCountNeverChangesTheHardwareDecision() {
        val smart = VoiceConfig(smartDuplex = true)
        repeat(7) {
            val cfg = VoiceLiveController.effectiveDuplex(smart, it % 2 == 0, it % 2 != 0)
            assertTrue(cfg.fullDuplex)
            val detector = BargeInDetector()
            repeat(4) { assertFalse(detector.accept(970f, 640)) }
            assertTrue(detector.accept(970f, 640))
        }
        assertFalse(VoiceLiveController.effectiveDuplex(VoiceConfig(), true, true).fullDuplex)
    }

    @Test fun preRollIsBoundedChronologicalOneShotAndCannotCrossRoutes() = runBlocking {
        val ring = PcmPreRoll()
        val signal = ByteArray(35_262) { (it % 251).toByte() }
        signal.asList().chunked(1264).forEach { ring.append(it.toByteArray()) }
        val expected = signal.copyOfRange(signal.size - 16_000, signal.size)
        assertArrayEquals(expected, ring.snapshot())
        var time = 0L
        val pending = PendingPreRoll<AutoCloseable>(this) { time }
        val cfg = VoiceConfig(accountVoice = true)
        var releases = 0
        val input = AutoCloseable { releases++ }
        val first = ring.snapshot()
        pending.store(first, cfg)
        assertFalse(pending.retain(ring.snapshot(), input))
        assertTrue(pending.retain(first, input))
        val received = checkNotNull(pending.take(cfg))
        assertArrayEquals(expected, received.pcm)
        assertSame(input, received.input)
        assertEquals(0, releases)
        received.close()
        assertEquals(1, releases)
        assertNull(pending.take(cfg))
        val expired = ring.snapshot()
        pending.store(expired, cfg)
        assertTrue(pending.retain(expired, input))
        time += 2_000_000_001L
        assertNull(pending.take(cfg))
        assertEquals(2, releases)
        assertTrue(expired.all { it == 0.toByte() })
        val system = VoiceConfig(asrVendor = VoiceVendor.SYSTEM_NATIVE)
        pending.store(ring.snapshot(), system)
        assertNull(pending.take(system))
        pending.store(ring.snapshot(), cfg)
        assertNull(pending.take(cfg.copy(asrEndpoint = "changed")))
        val muted = ring.snapshot()
        pending.store(muted, cfg)
        assertTrue(pending.retain(muted, input))
        pending.clear()
        assertEquals(3, releases)
        assertFalse(pending.retain(muted, input))
        assertNull(pending.take(cfg))
        ring.clear()
        assertEquals(0, ring.snapshot().size)
    }

    @Test fun unclaimedMicrophoneExpiresEvenIfNextTurnNeverStarts() = runBlocking {
        val pending = PendingPreRoll<AutoCloseable>(this)
        val pcm = byteArrayOf(1, 2)
        val cfg = VoiceConfig(accountVoice = true)
        val closed = CompletableDeferred<Unit>()
        pending.store(pcm, cfg)
        assertTrue(pending.retain(pcm, AutoCloseable { closed.complete(Unit) }))
        withTimeout(5000L) { closed.await() }
        assertArrayEquals(byteArrayOf(0, 0), pcm)
        assertNull(pending.take(cfg))
    }

    @Test fun expansionCoversSubstantiveRequestsAndRespectsBrevity() {
        for (text in listOf("今天头条", "讲讲量子力学", "分析走势", "为什么会下雨", "推荐两本书", "热点", "帮我润色",
            "当我想换一个工作环境又担心收入受到影响时该怎样选择", "Explain", "headlines", "Tell me about Paris",
            "What would be the best way for a beginner to get started?", "write", "draft", "translate", "analyze")) {
            assertTrue(text, VoiceDetailHeuristics.needsExpandedText(text))
        }
        for (text in listOf("你好", "在吗", "早安", "晚安", "谢谢", "好的", "再见", "hi", "hello", "ok", "thanks",
            "几点了", "今天几号", "天气怎么样", "简短说说新闻", "只说结论，分析一下", "不要展开讲", "voice only, explain",
            "Explain briefly", "用一句话讲讲头条")) {
            assertFalse(text, VoiceDetailHeuristics.needsExpandedText(text))
        }
    }

    @Test fun streamingDisplayAndSpeechStripMoodOpenAndCloseAcrossEverySplit() {
        val raw = "<mood:calm>等一下</Mood: calm >"
        for (i in 0..raw.length) {
            val parser = MoodTagParser()
            val text = parser.feed(raw.take(i)).text + parser.feed(raw.drop(i)).text + parser.flush().text
            assertEquals("等一下", text)
        }
        assertEquals("等一下", MoodTagParser.stripAll(raw).second)
        assertEquals("等一下", VoiceLiveController.cleanForTts(raw))
        assertEquals("a<b>b</b>", MoodTagParser.stripAll("a<b>b</b></mood:custom_key>").second)
    }

    @Test fun writtenFailureRetriesOnlyOnceAfterCleanOralCompletion() = runBlocking {
        withTimeout(5000L) {
            for (scenario in listOf("error", "empty", "throw", "partial", "no_done", "both_fail", "oral_failed")) {
                val attempts = AtomicInteger()
                val started = CompletableDeferred<Unit>()
                val oralFinished = CompletableDeferred<Unit>()
                val output = mutableListOf<String>()
                val model = object : BrainProvider {
                    override val mode = BrainMode.CLOUD
                    override fun isReady() = true
                    override fun stream(request: BrainRequest) = flow {
                        if (attempts.incrementAndGet() == 1) {
                            started.complete(Unit)
                            when (scenario) {
                                "empty" -> emit(BrainChunk.Token("  "))
                                "throw" -> error("rate limited")
                                "no_done" -> {
                                    emit(BrainChunk.Token("unfinished"))
                                    return@flow
                                }
                                else -> {
                                    if (scenario == "partial") emit(BrainChunk.Token("incomplete"))
                                    emit(BrainChunk.Error("429"))
                                }
                            }
                        } else {
                            assertTrue(oralFinished.isCompleted)
                            if (scenario == "both_fail") emit(BrainChunk.Error("429"))
                            else {
                                emit(BrainChunk.Token("## Details"))
                                emit(BrainChunk.Token("\n- More</mood:calm>"))
                            }
                        }
                        emit(BrainChunk.Done)
                    }
                }
                val request = BrainRequest(listOf(ChatTurn(ChatRole.SYSTEM, "test"), ChatTurn(ChatRole.USER, "头条")))
                BrainRouter(model, MimicBrain()).homeVoiceReply(request, true, { output.add(it) }) {
                    started.await()
                    oralFinished.complete(Unit)
                    scenario != "oral_failed"
                }
                assertEquals(if (scenario == "oral_failed") 1 else 2, attempts.get())
                when (scenario) {
                    "oral_failed" -> assertTrue(output.isEmpty())
                    "both_fail" -> assertEquals(uiString(R.string.ui_voice_detail_unavailable), output.single())
                    else -> assertEquals(listOf("## Details", "## Details\n- More"), output.takeLast(2))
                }
            }
        }
    }

    @Test fun cancelledTurnCannotStartASequentialRetry() = runBlocking {
        val attempts = AtomicInteger()
        val failed = CompletableDeferred<Unit>()
        val model = object : BrainProvider {
            override val mode = BrainMode.CLOUD
            override fun isReady() = true
            override fun stream(request: BrainRequest) = flow {
                attempts.incrementAndGet()
                emit(BrainChunk.Error("429"))
                failed.complete(Unit)
            }
        }
        val request = BrainRequest(listOf(ChatTurn(ChatRole.SYSTEM, "test"), ChatTurn(ChatRole.USER, "头条")))
        val turn = launch {
            BrainRouter(model, MimicBrain()).homeVoiceReply(request, true, { fail("Cancelled") }) {
                awaitCancellation()
            }
        }
        withTimeout(5000L) { failed.await() }
        turn.cancelAndJoin()
        assertEquals(1, attempts.get())
    }

    @Test fun publicDefaultsAreAllowlistedAndLocalOverridesWinAcrossRestarts() {
        val build = listOf(File("build.gradle.kts"), File("app/build.gradle.kts")).first {
            it.readText().contains("publicOAuthDefaults")
        }.readText()
        val publicFields = BuildConfig::class.java.fields.map { it.name }.filter { it.startsWith("OAUTH_") }
        assertEquals(setOf("OAUTH_BROKER_URL", "OAUTH_FEISHU_CLIENT_ID", "OAUTH_DINGTALK_CLIENT_ID",
            "OAUTH_GOOGLE_CLIENT_ID"), publicFields.toSet())
        assertTrue(publicFields.all { it in build })
        assertTrue("getProperty(name, \"\")" in build)
        assertFalse(build.contains("client_secret", true))
        assertFalse(build.contains("_SECRET", true))
        val store = JsonStore(temp.root)
        val id = ConnectorCatalog.FEISHU
        fun hub() = NimConnectorHub(store, publicBroker = "https://broker.invalid",
            publicClients = mapOf(id to "public-fixture"))
        hub().use {
            assertTrue(it.oauth.setup(id).canBeginAuthorization)
            it.configureOAuthClient(id, "override-fixture", brokerUrl = "https://other.invalid")
        }
        hub().use {
            assertEquals("override-fixture", it.oauthConfig(id).clientId)
            assertEquals("https://other.invalid", it.oauthConfig(id).brokerUrl)
            assertFalse(it.oauth.snapshot(id).connected)
        }
    }

    private fun send(port: Int, query: String, host: String = "127.0.0.1:$port"): String =
        Socket("127.0.0.1", port).use { socket ->
            socket.soTimeout = 4000
            val request = "GET /oauth/callback?$query HTTP/1.1\r\nHost: $host\r\n\r\n"
            socket.getOutputStream().write(request.toByteArray())
            socket.getInputStream().bufferedReader().readText()
        }

    @Test fun oneTapDingTalkValidatesLoopbackAndExchangesWithoutCopyPaste() = runBlocking {
        val app = ConnectorCatalog.dingtalk
        assertEquals(app.id, HubApp.DINGTALK.oauthId)
        assertTrue(HubApp.DINGTALK.hasWrites && app.requiresBroker)
        assertEquals("consent", app.extraAuthorizationParameters["prompt"])
        assertEquals(5, app.approvalActions.size)
        assertTrue(app.approvalScopes.none { it in app.authorizationScopes() })
        val calls = AtomicInteger()
        val fake = object : OAuthTokenTransport {
            override suspend fun exchange(request: OAuthTokenRequest): OAuthTokenResponse {
                calls.incrementAndGet()
                assertEquals("test+code", request.code)
                assertNull(request.codeVerifier)
                assertEquals("https://broker.invalid", request.brokerUrl)
                return OAuthTokenResponse("access-fixture")
            }
            override suspend fun refresh(request: OAuthTokenRequest) = error("unexpected refresh")
            override suspend fun revoke(request: OAuthRevokeRequest) = Unit
        }
        ConnectorLoopbackCallback().use { occupied ->
            NimConnectorHub(transport = fake, publicClients = mapOf(app.id to "fixture-id"),
                publicBroker = "https://broker.invalid").use { hub ->
                val request = (hub.beginOAuthAuthorization(app.id) as OAuthStart.Ready).request
                assertNotEquals(occupied.redirect, request.redirectUri)
                assertEquals(listOf("openid", "corpid"), request.scopes)
                val port = URI(request.redirectUri).port
                val query = "state=" + request.state + "&authCode=test%2Bcode"
                for (bad in listOf("code=x", "state=wrong&code=x", "$query&code=x", "$query&error=denied",
                    "$query&state=x", "$query#part")) assertTrue(send(port, bad).startsWith("HTTP/1.1 400"))
                assertTrue(send(port, query, "other.invalid").startsWith("HTTP/1.1 400"))
                assertEquals(0, calls.get())
                val page = send(port, query)
                assertTrue(page.startsWith("HTTP/1.1 200") && "返回 Sunaro" in page)
                assertFalse(request.state in page || "test%2Bcode" in page)
                withTimeout(4000) { hub.overview.first { state -> state.oauthApps.any { it.id == app.id && it.connected } } }
                assertEquals(1, calls.get())
                assertTrue(runCatching { hub.completeOAuthCallback(request.redirectUri + "?" + query) }.isFailure)
            }
        }
    }

    @Test fun browserFailureAndRefusalReleasePendingGrant() = runBlocking {
        NimConnectorHub(publicClients = mapOf("slack" to "fixture-client"), publicBroker = "").use { hub ->
            assertNotNull(launchConnectorAuthorization(hub, "slack") { error("no browser") })
            assertEquals(OAuthSessionStatus.DISCONNECTED, hub.oauth.snapshot("slack").status)
            val req = (hub.beginOAuthAuthorization("slack") as OAuthStart.Ready).request
            assertTrue(send(URI(req.redirectUri).port, "error=access_denied&state=" + req.state).contains("200 OK"))
            withTimeout(4000) { hub.overview.first { hub.oauth.snapshot("slack").status == OAuthSessionStatus.DISCONNECTED } }
            assertFalse(hub.oauth.snapshot("slack").connected)
        }
    }

    @Test fun customCallbackUpgradesOnlyApprovedScopesAndPinsRefreshToTheOriginalBroker() = runBlocking {
        val app = ConnectorCatalog.feishu
        val store = InMemoryOAuthTokenStore()
        val fake = object : OAuthTokenTransport {
            override suspend fun exchange(request: OAuthTokenRequest): OAuthTokenResponse {
                assertEquals(ConnectorCatalog.CALLBACK_URI_EXAMPLE, request.redirectUri)
                assertNotNull(request.codeVerifier)
                return OAuthTokenResponse("access-fixture", refreshToken = "refresh-fixture")
            }
            override suspend fun refresh(request: OAuthTokenRequest): OAuthTokenResponse =
                throw AssertionError("A changed broker must never receive an existing refresh token")
            override suspend fun revoke(request: OAuthRevokeRequest) = Unit
        }
        fun session(base: String) = OAuthSessionManager(fake,
            mapOf(app.id to OAuthClientConfig(app.id, "public-fixture", brokerUrl = base)), store)
        val manager = session("https://broker.invalid")
        for (actions in listOf(emptySet(), setOf("update-task"))) {
            val start = manager.beginAuthorization(app.id, ConnectorCatalog.CALLBACK_URI_EXAMPLE, actions)
            val req = (start as OAuthStart.Ready).request
            val result = manager.completeAuthorization(req.redirectUri + "?code=test&state=" + req.state)
            val scopes = (result as OAuthCompletion.Connected).session.scopes
            assertTrue(scopes.containsAll(app.readOnlyScopes))
            assertEquals(if (actions.isEmpty()) emptySet<String>() else setOf("task:task:write"),
                scopes.intersect(app.approvalScopes.toSet()))
        }
        val changed = session("https://other.invalid")
        val error = runCatching { changed.refreshAccessToken(app.id) }.exceptionOrNull()
        assertTrue(error is OAuthException.ReauthenticationRequired)
    }

    @Test fun brokerPostsOnlyGrantFieldsAndNeverFollowsRedirects() = runBlocking {
        val urls = mutableListOf<String>()
        val bodies = mutableListOf<String>()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            urls.add(req.url.encodedPath)
            assertEquals("application/json", req.body!!.contentType().toString().substringBefore(';'))
            bodies.add(Buffer().also { req.body!!.writeTo(it) }.readUtf8())
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1).message("fixture")
                .header("Location", "https://other.invalid/")
                .code(if (urls.size > 2) 307 else 200)
                .body(("{" + listOf("\"access" + "_token\":\"access-fixture\"", "\"refresh" + "_token\":\"refresh-fixture\"", "\"expires_in\":3600").joinToString(",") + "}").toResponseBody())
                .build()
        }.build()
        val transport = OAuthHttpTokenTransport(http)
        val app = ConnectorCatalog.feishu
        val config = OAuthClientConfig(app.id, "public-fixture", brokerUrl = "https://broker.invalid/base/")
        val manager = OAuthSessionManager(transport, mapOf(app.id to config))
        val req = (manager.beginAuthorization(app.id, ConnectorLoopbackCallback.DEFAULT_REDIRECT) as OAuthStart.Ready).request
        manager.completeAuthorization(req.redirectUri + "?code=test&state=" + req.state)
        manager.refreshAccessToken(app.id)
        assertTrue(runCatching { manager.refreshAccessToken(app.id) }.isFailure)
        assertEquals(listOf("/base/oauth/token", "/base/oauth/refresh", "/base/oauth/refresh"), urls)
        val keys = bodies.map { CoreJson.parseToJsonElement(it).jsonObject.keys }
        assertEquals(setOf("connector_id", "grant_type", "code", "redirect_uri", "code_verifier"), keys[0])
        assertEquals(setOf("connector_id", "grant_type", "refresh_token"), keys[1])
        for (url in listOf("http://broker.invalid", "https://user:@broker.invalid", "https://broker.invalid/?q",
            "https://broker.invalid/#x", "https://broker.invalid/../base")) assertFalse(url, validBrokerUrl(url))
    }
}
