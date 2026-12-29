// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.brain

import io.sunaro.app.BuildConfig
import io.sunaro.app.core.store.CoreHttp
import io.sunaro.app.core.store.CoreJson
import io.sunaro.app.core.store.awaitResponse
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.UUID
import java.util.concurrent.TimeUnit

/** Use Sunaro's own identity and a fresh nonce. No cookies or hardware identifiers. */
internal class DeepSeekBrowser(
    private val transport: OkHttpClient = client,
    private val exchanging: () -> Unit = {}
) : BrowserSignIn.Provider<String> {
    override val authorizationOrigin = "https://platform.deepseek.com/".toHttpUrl()
    private var pending: String? = null
    override var authorizationLifetimeMs = 0L
        private set
    private var issued: String? = null

    init {
        require(!transport.followRedirects && !transport.retryOnConnectionFailure)
    }

    override suspend fun begin(redirect: String, state: String, challengeS256: String): HttpUrl {
        check(pending == null) { "Authorization already pending" }
        val data = post("dsh/auth_init", buildJsonObject {
            put("code_challenge", challengeS256)
            put("code_challenge_method", "S256")
            put("state", state)
            put("redirect_uri", redirect)
            put("locale", "zh_CN")
            put("login_source", "web")
        })
        pending = data.getValue("authorize_id").jsonPrimitive.let {
            require(it.isString && it.content.isNotBlank())
            it.content
        }
        val lifetime = data.getValue("expires_in").jsonPrimitive.double
        require(lifetime.isFinite() && lifetime > 0)
        authorizationLifetimeMs = (lifetime * 1000L).toLong().coerceIn(1L, 120_000L)
        return destination(data, "authorize_url", "/dsh/authorize")
    }

    override suspend fun exchange(redirect: String, code: String, verifier: String): String {
        check(pending != null)
        val caller = currentCoroutineContext()
        caller.ensureActive()
        exchanging()
        val payload = buildJsonObject {
            put("code", code)
            put("code_verifier", verifier)
            put("redirect_uri", redirect)
            put("device_id", UUID.randomUUID().toString())
            put("device_model", "Sunaro")
            put("os_version", "Android")
        }
        // A one-time code can have been consumed even if cancellation races the response.
        // Receive the result of this one bounded request so the session can revoke the
        // issued grant. No verification or persistence is admitted after cancellation.
        val value = withContext(NonCancellable) {
            caller.ensureActive()
            withTimeout(25_000) {
                val data = post("dsh/auth_exchange", payload)
                val grant = data.getValue("token").jsonPrimitive
                require(grant.isString && validToken(grant.content))
                issued = grant.content
                pending = null
                destination(data, "authorized_url", "/dsh/authorized")
                grant.content
            }
        }
        caller.ensureActive()
        return value
    }

    // Covers cancellation between a successful exchange and the coroutine returning to its caller.
    suspend fun revokeUncommitted() {
        val grant = issued ?: return
        issued = null
        withContext(NonCancellable + Dispatchers.IO) {
            withTimeoutOrNull(4000) {
                runCatching { revoke(grant) }.onFailure { if (it is CancellationException) throw it }
            }
        }
    }

    override suspend fun cancel(verifier: String) {
        val id = pending ?: return
        pending = null
        withContext(NonCancellable + Dispatchers.IO) {
            withTimeoutOrNull(2500L) {
                runCatching { post("dsh/auth_cancel", buildJsonObject {
                    put("authorize_id", id)
                    put("code_verifier", verifier)
                }) }.onFailure { if (it is CancellationException) throw it }
            }
        }
    }

    private suspend fun post(path: String, payload: JsonObject, grant: String? = null): JsonObject {
        val url = authorizationOrigin.newBuilder().addPathSegments("auth-api/v0/$path").build()
        val request = request(url, grant)
            .post(payload.toString().toRequestBody("application/json".toMediaType())).build()
        return withContext(Dispatchers.IO) {
            transport.newCall(request).awaitResponse().use { response ->
                checkResponse(response.code)
                val root = CoreJson.parseToJsonElement(response.peekBody(65536).string()).jsonObject
                if (root["code"]?.jsonPrimitive?.intOrNull == 40003) throw BrowserSignIn.Denied()
                check(root["code"]?.jsonPrimitive?.intOrNull == 0)
                val body = root.getValue("data").jsonObject
                if (body["biz_code"]?.jsonPrimitive?.intOrNull != 0) {
                    if (grant != null) throw ConnectionFailure(LoginState.PLATFORM_ERROR)
                    throw BrowserSignIn.Denied()
                }
                (body["biz_data"] as? JsonObject) ?: buildJsonObject {}
            }
        }
    }

    suspend fun revoke(grant: String) {
        try { post("users/logout", buildJsonObject {}, grant) }
        catch (_: BrowserSignIn.Denied) { /* Already invalid. */ }
    }

    suspend fun verifyCatalog(grant: String) {
        val catalog = request("https://api.deepseek.com/models".toHttpUrl(), grant).build()
        transport.newCall(catalog).awaitResponse().use { response ->
            checkResponse(response.code)
            if (!DeepSeekChat.supportsFlash(response.peekBody(262144).string())) {
                throw ConnectionFailure(LoginState.MODEL_UNAVAILABLE)
            }
        }
    }

    private fun checkResponse(status: Int) = when (status) {
        in 200..299 -> Unit
        401 -> throw BrowserSignIn.Denied()
        429, in 500..599 -> throw ConnectionFailure(LoginState.BUSY)
        else -> throw ConnectionFailure(LoginState.PLATFORM_ERROR)
    }

    companion object {
        val client by lazy {
            CoreHttp.shared.newBuilder().retryOnConnectionFailure(false).followRedirects(false)
                .callTimeout(25, TimeUnit.SECONDS).build()
        }

        val streamClient by lazy {
            CoreHttp.shared.newBuilder().retryOnConnectionFailure(false).followRedirects(false)
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(60, TimeUnit.SECONDS)
                .callTimeout(0, TimeUnit.MILLISECONDS).build()
        }

        fun validToken(input: String) = input.length in 1..8192 && input.all { it.code in 33..126 }

        fun destination(data: JsonObject, field: String, path: String): HttpUrl {
            val value = data[field] as? JsonPrimitive
            require(value != null && value.isString)
            val url = value.content.toHttpUrl()
            require(url.isHttps && url.host == "platform.deepseek.com" && url.port == 443 &&
                url.username.isEmpty() && url.password.isEmpty() && url.query == null &&
                url.fragment == null && url.encodedPath == path)
            return url
        }

        fun request(url: HttpUrl, grant: String?): Request.Builder {
            require(url.isHttps && url.port == 443 && url.username.isEmpty() && url.password.isEmpty() &&
                url.query == null && url.fragment == null)
            val allowed = when (url.host) {
                "platform.deepseek.com" -> if (grant == null)
                    url.encodedPath in setOf("/auth-api/v0/dsh/auth_init", "/auth-api/v0/dsh/auth_exchange",
                        "/auth-api/v0/dsh/auth_cancel") else url.encodedPath in setOf("/auth-api/v0/users/logout", "/api/v0/users/get_user_summary")
                "api.deepseek.com" -> grant != null && url.encodedPath in setOf("/models", "/anthropic/v1/messages",
                    "/v1/tools/asr", "/v1/tools/tts")
                else -> false
            }
            require(allowed && (grant == null || validToken(grant)))
            return Request.Builder().url(url)
                .header("User-Agent", "Sunaro/${BuildConfig.VERSION_NAME}")
                .header("x-client-platform", "web")
                .header("x-client-version", BuildConfig.VERSION_NAME)
                .apply {
                    if (url.host == "platform.deepseek.com") {
                        header("x-client-bundle-id", "")
                        header("x-client-locale", "zh_CN")
                        // The account view uses UTC. Do not transmit the device's time zone.
                        header("x-client-timezone-offset", "0")
                    }
                }
                .apply { if (grant != null) header("x-dsh-auth-token", grant) }
        }
    }
}
