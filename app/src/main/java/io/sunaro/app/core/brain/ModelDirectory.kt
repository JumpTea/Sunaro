// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.brain

import io.sunaro.app.core.store.CoreHttp
import io.sunaro.app.core.store.awaitResponse
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request

/** A short-lived, in-process cache. Credentials, server errors and model IDs stay out of logs and disk. */
internal class ModelDirectory(
    private val credentials: () -> Pair<BrainConfig, String>,
    private val fetch: suspend (Request) -> String = ::fetchModels,
    private val clock: () -> Long = System::nanoTime
) {
    private val lock = Mutex()
    private var cached: List<String> = emptyList()
    private var identity: ByteArray? = null
    private var at = 0L

    suspend fun list(): List<String> = withContext(Dispatchers.IO) {
        lock.withLock {
            try {
                val (config, key) = credentials()
                if (key.isBlank()) return@withLock emptyList()
                val url = config.endpoint.trimEnd('/').removeSuffix("/chat/completions").toHttpUrlOrNull()
                    ?: return@withLock emptyList()
                if (!url.isHttps || url.username.isNotEmpty() || url.password.isNotEmpty() ||
                    url.query != null || url.fragment != null) return@withLock emptyList()
                val target = url.newBuilder().addPathSegment("models").build()
                val fingerprint = MessageDigest.getInstance("SHA-256").digest("$target\n$key".toByteArray())
                if (fingerprint.contentEquals(identity) && clock() - at in 0L until TimeUnit.MINUTES.toNanos(5))
                    return@withLock cached
                val request = Request.Builder().url(target).header("Authorization", "Bearer $key").build()
                val models = parse(fetch(request))
                val (now, currentKey) = credentials()
                if (now.endpoint != config.endpoint || currentKey != key) return@withLock emptyList()
                identity = fingerprint
                at = clock()
                cached = models
                models
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) { emptyList() }
        }
    }

    companion object {
        private val safe = Regex("""[a-zA-Z0-9][a-zA-Z0-9._:/@+-]{0,127}""")
        fun parse(body: String): List<String> {
            if (body.length > MAX_RESPONSE) return emptyList()
            val items = (Json.parseToJsonElement(body) as? JsonObject)?.get("data") as? JsonArray ?: return emptyList()
            return items.asSequence().mapNotNull { (it as? JsonObject)?.get("id") as? JsonPrimitive }
                .filter { it.isString }.map { it.content }
                .filter { safe.matches(it) && "://" !in it && ".." !in it }.distinct().take(64).toList()
        }
    }
}

private const val MAX_RESPONSE = 256 * 1024

private suspend fun fetchModels(request: Request): String {
    val client = CoreHttp.client(3, 3).newBuilder().callTimeout(4, TimeUnit.SECONDS)
        .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false).build()
    return client.newCall(request).awaitResponse().use { response ->
        check(response.isSuccessful)
        val body = response.peekBody(MAX_RESPONSE + 1L).bytes()
        check(body.size <= MAX_RESPONSE)
        body.decodeToString(throwOnInvalidSequence = true)
    }
}
