// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.world

import io.sunaro.app.core.brain.BrowserSignIn
import io.sunaro.app.core.store.CoreHttp
import io.sunaro.app.core.store.awaitResponse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

@Serializable
internal class HomeGrant(
    val address: String,
    val clientId: String,
    val refresh: String,
    val access: String,
    val expires: Long
) {
    fun sealInput(): String = MARKER + Json.encodeToString(serializer(), this)

    companion object {
        // The reserved prefix contains whitespace which a pasted bearer token cannot contain.
        const val MARKER = "ha-oauth-1\n"

        private val CLIENT_ID = Regex("http://127\\.0\\.0\\.1:([1-9][0-9]{0,4})/sunaro")

        fun parse(value: String, address: String): HomeGrant? {
            if (!value.startsWith(MARKER)) return null
            return runCatching {
                val result = Json.decodeFromString(serializer(), value.removePrefix(MARKER))
                require(result.address == address && secureHomeAddress(address) == address)
                val port = CLIENT_ID.matchEntire(result.clientId)?.groupValues?.get(1)?.toIntOrNull()
                require(port != null && port in 1..65535)
                require(validToken(result.refresh) && validToken(result.access) && result.expires > 0)
                result
            }.getOrNull()
        }

        fun validToken(value: String) = value.length in 1..8192 && value.all { it.code in 33..126 }
    }
}

/** The same loopback port identifies this grant for its lifetime. The browser only sees a PKCE challenge. */
internal class HomeAuthorization(
    private val address: String,
    private val http: OkHttpClient = client,
    private val clock: () -> Long = System::currentTimeMillis
) : BrowserSignIn.Provider<HomeGrant> {
    init {
        require(secureHomeAddress(address) == address)
        require(!http.followRedirects && !http.followSslRedirects && !http.retryOnConnectionFailure)
    }

    override val authorizationOrigin: HttpUrl = address.toHttpUrl().newBuilder().encodedPath("/").build()
    private var initiated: String? = null
    @Volatile private var exchanged: HomeGrant? = null

    // A cancellation can race delivery of the grant from BrowserSignIn's IO context.
    override suspend fun cancel(verifier: String) {
        initiated = null
        val pending = exchanged ?: return
        exchanged = null
        revoke(pending)
    }

    private fun clientId(redirect: String): String {
        val callback = redirect.toHttpUrl()
        require(callback.scheme == "http" && callback.host == "127.0.0.1" && callback.port in 1..65535 &&
            callback.encodedPath == "/oauth/callback" && callback.query == null && callback.fragment == null &&
            callback.username.isEmpty() && callback.password.isEmpty())
        return "http://127.0.0.1:" + callback.port + "/sunaro"
    }

    override suspend fun begin(redirect: String, state: String, challengeS256: String): HttpUrl {
        check(initiated == null && exchanged == null)
        val id = clientId(redirect)
        initiated = redirect
        return "$address/auth/authorize".toHttpUrl().newBuilder()
            .addQueryParameter("client_id", id)
            .addQueryParameter("redirect_uri", redirect)
            .addQueryParameter("response_type", "code")
            .addQueryParameter("state", state)
            .addQueryParameter("code_challenge", challengeS256)
            .addQueryParameter("code_challenge_method", "S256")
            .build()
    }

    override suspend fun exchange(redirect: String, code: String, verifier: String): HomeGrant {
        check(initiated == redirect)
        initiated = null
        val id = clientId(redirect)
        return grant(id, FormBody.Builder()
            .add("grant_type", "authorization_code")
            .add("client_id", id)
            .add("code", code)
            .add("code_verifier", verifier).build()).also { exchanged = it }
    }

    suspend fun renew(old: HomeGrant, current: () -> Boolean = { true }): HomeGrant {
        require(old.address == address)
        return grant(old.clientId, FormBody.Builder()
            .add("grant_type", "refresh_token")
            .add("client_id", old.clientId)
            .add("refresh_token", old.refresh).build(), old.refresh, current)
    }

    /** Verify a replacement at the selected origin without reading devices or changing the saved grant. */
    suspend fun checkReplacement(token: String, current: () -> Boolean) = withContext(Dispatchers.IO) {
        if (!HomeGrant.validToken(token)) throw DiscoveryFailure(DiscoveryIssue.ACCESS)
        if (!current()) throw DiscoveryFailure(DiscoveryIssue.CONNECTION)
        val request = Request.Builder().url("$address/api/")
            .header("Authorization", "Bearer $token").get().build()
        try {
            http.homeCall(request, current).awaitResponse().use { response ->
                if (response.code != 200) throw DiscoveryFailure(when (response.code) {
                    401, 403 -> DiscoveryIssue.ACCESS
                    404, in 300..399 -> DiscoveryIssue.ADDRESS
                    else -> DiscoveryIssue.SERVER
                })
                val body = response.body ?: throw DiscoveryFailure(DiscoveryIssue.RESPONSE)
                if (body.source().request(4097)) throw DiscoveryFailure(DiscoveryIssue.RESPONSE)
                val message = Json.parseToJsonElement(body.string()).jsonObject["message"]?.jsonPrimitive
                if (message?.isString != true || message.content != "API running.") {
                    throw DiscoveryFailure(DiscoveryIssue.RESPONSE)
                }
            }
        } catch (failure: DiscoveryFailure) {
            throw failure
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: java.io.IOException) {
            throw DiscoveryFailure(DiscoveryIssue.CONNECTION)
        } catch (_: Exception) {
            throw DiscoveryFailure(DiscoveryIssue.RESPONSE)
        }
    }

    private suspend fun grant(
        id: String, form: FormBody, prior: String? = null, current: () -> Boolean = { true }
    ): HomeGrant {
        val req = Request.Builder().url("$address/auth/token").post(form).build()
        val data = try {
            http.homeCall(req, current).awaitResponse().use {
                if (!it.isSuccessful) {
                    throw DiscoveryFailure(if (it.code in setOf(400, 401, 403)) DiscoveryIssue.ACCESS else DiscoveryIssue.SERVER)
                }
                val raw = it.peekBody(48 * 1024L).string()
                Json.parseToJsonElement(raw).jsonObject
            }
        } catch (failure: DiscoveryFailure) {
            throw failure
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: java.io.IOException) {
            throw DiscoveryFailure(DiscoveryIssue.CONNECTION)
        } catch (_: Exception) {
            throw DiscoveryFailure(DiscoveryIssue.RESPONSE)
        }
        return try {
            fun token(key: String) = data.getValue(key).jsonPrimitive.also {
                require(it.isString && HomeGrant.validToken(it.content))
            }.content
            require(data.getValue("token_type").jsonPrimitive.content.equals("Bearer", ignoreCase = true))
            val expires = data.getValue("expires_in").jsonPrimitive
            require(!expires.isString)
            val seconds = expires.long
            require(seconds in 1..86_400 * 30L)
            val refresh = prior ?: token("refresh_token")
            val lifetime = seconds * 1000L
            val now = clock()
            require(now <= Long.MAX_VALUE - lifetime)
            HomeGrant(address, id, refresh, token("access_token"), now + lifetime)
        } catch (failure: DiscoveryFailure) {
            throw failure
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            throw DiscoveryFailure(DiscoveryIssue.RESPONSE)
        }
    }

    suspend fun revoke(old: HomeGrant): Boolean = withContext(NonCancellable) {
        require(old.address == address)
        withTimeoutOrNull(5_000) {
            val request = Request.Builder().url("$address/auth/revoke")
                .post(FormBody.Builder().add("token", old.refresh).build()).build()
            try {
                http.homeCall(request).awaitResponse().use { it.isSuccessful }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) { false }
        } ?: false
    }

    companion object {
        val client: OkHttpClient by lazy {
            CoreHttp.client(connectSec = 8, readSec = 12).newBuilder()
                .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
                .callTimeout(20, TimeUnit.SECONDS).build()
        }
    }
}

/** Refresh only before a read or a new command. Never replay a device command on HTTP 401. */
internal class HomeAccess(
    private val current: (HomeAssistantConfig) -> Boolean,
    private val read: (String) -> String?,
    private val expire: (HomeAssistantConfig) -> Unit,
    private val renew: (suspend (HomeGrant) -> HomeGrant)? = null,
    private val clock: () -> Long = System::currentTimeMillis
) {
    private val mutex = Mutex()
    private var cached: Pair<HomeAssistantConfig, HomeGrant>? = null

    suspend fun token(home: HomeAssistantConfig): String? = mutex.withLock {
        if (cached?.first?.let { !current(it) } == true) cached = null
        if (!home.enabled || !current(home)) return null
        val saved = read(home.slot) ?: return null
        if (!current(home)) return null
        if (!saved.startsWith(HomeGrant.MARKER)) return saved.takeIf(HomeGrant::validToken)
        val grant = HomeGrant.parse(saved, home.baseUrl) ?: return null
        val last = cached?.takeIf { it.first === home && it.second.refresh == grant.refresh }?.second ?: grant
        val now = clock()
        val isFresh = last.expires > now && (now > Long.MAX_VALUE - 30_000L || last.expires > now + 30_000L)
        if (isFresh) return last.access
        val fresh = try {
            renew?.invoke(last) ?: HomeAuthorization(last.address).renew(last) { current(home) }
        } catch (failure: DiscoveryFailure) {
            if (failure.issue == DiscoveryIssue.ACCESS && current(home)) {
                cached = null
                expire(home)
            }
            throw failure
        }
        if (!current(home) || fresh.address != home.baseUrl) return null
        cached = home to fresh
        fresh.access
    }
}
