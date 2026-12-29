// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.brain

import android.util.Log
import io.sunaro.app.R
import io.sunaro.app.core.letters.LetterTarget
import io.sunaro.app.core.privacy.OutboundPrivacyGateway
import io.sunaro.app.core.store.CoreJson
import io.sunaro.app.core.store.SecretStore
import io.sunaro.app.core.store.awaitResponse
import io.sunaro.app.uiString
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.serialization.json.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap

internal class DeepSeekChat(
    credentials: AccountCredentials,
    private val transport: okhttp3.Call.Factory? = null,
    private val warn: (String) -> Unit = { Log.w("SunaroBrain", it) },
    private val homeEffort: () -> ReasoningEffort = { ReasoningEffort.DEFAULT },
    resetUses: () -> Unit = {}
) : BrainProvider {
    constructor(secrets: SecretStore, homeEffort: () -> ReasoningEffort = { ReasoningEffort.DEFAULT },
        resetUses: () -> Unit = {}) : this(StoredGrant(secrets), homeEffort = homeEffort, resetUses = resetUses)

    private val active = ConcurrentHashMap.newKeySet<okhttp3.Call>()
    val session = DeepSeekSession(credentials, resetUses, cancelCalls = {
        active.forEach { it.cancel() }
        active.clear()
    })
    val signedIn = session.signedIn

    override val mode = BrainMode.CLOUD
    override fun isReady() = signedIn.value
    override fun servesDeepSeek() = isReady()
    override fun visionTarget() = if (isReady()) VisionTarget.account(session.generation) else null

    internal suspend fun <T> tool(
        target: AccountTool, body: okhttp3.RequestBody? = null, read: suspend (okhttp3.Response) -> T
    ): T = withContext(Dispatchers.IO) {
        check(isReady())
        val epoch = session.generation
        val grant = checkNotNull(session.current(epoch))
        val request = DeepSeekBrowser.request(target.url.toHttpUrl(), grant)
        if (target != AccountTool.BALANCE) request.post(requireNotNull(body))
        val call = DeepSeekBrowser.client.newCall(request.build())
        // Playback backpressure counts towards the HTTP call deadline.
        if (target == AccountTool.TTS) call.timeout().timeout(3, java.util.concurrent.TimeUnit.MINUTES)
        active.add(call)
        val guard = launch(start = CoroutineStart.UNDISPATCHED) {
            try { awaitCancellation() } finally { call.cancel() }
        }
        try {
            check(call in active && session.current(epoch) == grant)
            call.awaitResponse().use { response ->
                if (response.code == 401) session.expire(epoch)
                check(response.isSuccessful) { "账号请求失败（HTTP ${response.code}）" }
                val result = try { read(response) }
                catch (e: BrowserSignIn.Denied) {
                    session.expire(epoch)
                    throw e
                }
                ensureActive()
                check(isReady() && call in active)
                result
            }
        } finally {
            active.remove(call)
            guard.cancel()
            call.cancel()
        }
    }

    override fun stream(request: BrainRequest): Flow<BrainChunk> = flow {
        val epoch = session.generation
        fun approved() = !request.isVision || request.approvedVision?.matches(visionTarget()) == true
        if (!isReady() || !approved()) throw IOException(AUTH_CHANGED)
        val safeRequest = OutboundPrivacyGateway.redactRequest(request)
        val json = messages(safeRequest, homeEffort())
        val grant = session.current(epoch) ?: throw IOException(AUTH_CHANGED)
        val req = DeepSeekBrowser.request("https://api.deepseek.com/anthropic/v1/messages".toHttpUrl(), grant)
            .header("anthropic-version", "2023-06-01")
            .header("Accept", "text/event-stream")
            .post(json.toRequestBody("application/json".toMediaType())).build()
        val call = (transport ?: DeepSeekBrowser.streamClient).newCall(req)
        active.add(call)
        val cancel = currentCoroutineContext().job
        val guard = CoroutineScope(currentCoroutineContext()).launch(start = CoroutineStart.UNDISPATCHED) {
            try { awaitCancellation() } finally { call.cancel() }
        }
        try {
            if (call !in active || session.current(epoch) != grant || !approved()) throw IOException(AUTH_CHANGED)
            val dispatch = currentCoroutineContext()[ProfileDispatch]
            val result = if (dispatch == null) call.awaitResponse() else call.awaitResponse { enqueue ->
                dispatch.submit(LetterTarget.ACCOUNT, enqueue) != null
            }
            result.use { response ->
                if (!response.isSuccessful) {
                    val code = response.code
                    warn("DeepSeek HTTP $code: ${safeReason(response)}")
                    if (code == 401) session.expire(epoch)
                    emit(BrainChunk.Error(when (code) {
                        401 -> uiString(R.string.ui_seek_expired)
                        403 -> uiString(R.string.ui_seek_forbidden)
                        429 -> uiString(R.string.ui_seek_rate_limit)
                        in 500..599 -> uiString(R.string.ui_seek_service_error, code)
                        else -> uiString(R.string.ui_seek_request_error, code)
                    }))
                    return@flow
                }
                val source = checkNotNull(response.body).source()
                var received = false
                while (true) {
                    cancel.ensureActive()
                    // Bound each event even if a peer never sends a newline. Allow a final unterminated line.
                    if (source.indexOf(10, 0, LINE_LIMIT + 1) < 0 && source.buffer.size > LINE_LIMIT)
                        throw IOException()
                    val line = source.readUtf8Line()
                    cancel.ensureActive()
                    if (call !in active) throw IOException(AUTH_CHANGED)
                    if (line == null) {
                        if (!received) throw IOException()
                        emit(BrainChunk.Done)
                        return@flow
                    }
                    if (!line.startsWith("data:")) continue
                    val chunk = parseEvent(line.drop(5).trim()) ?: continue
                    if (chunk is BrainChunk.Token && chunk.text.isNotEmpty()) received = true
                    if (chunk == BrainChunk.Done && !received) throw IOException()
                    emit(chunk)
                    if (chunk == BrainChunk.Done || chunk is BrainChunk.Error) return@flow
                }
            }
        } catch (e: IOException) {
            if (session.generation !== epoch) throw IOException(AUTH_CHANGED)
            throw e
        } finally {
            active.remove(call)
            guard.cancel()
            call.cancel()
        }
    }.catch { e ->
        if (e is CancellationException) throw e
        currentCoroutineContext().ensureActive()
        warn("DeepSeek stream failed: ${e::class.java.simpleName}")
        emit(BrainChunk.Error(uiString(when (e) {
            is SocketTimeoutException -> R.string.ui_seek_response_timeout
            is UnknownHostException -> R.string.ui_seek_unreachable
            is IOException -> if (e.message == AUTH_CHANGED) R.string.ui_chat_state_changed else R.string.ui_seek_interrupted
            else -> R.string.ui_seek_incomplete
        })))
    }.flowOn(Dispatchers.IO)

    companion object {
        private const val MODEL = VisionTarget.FLASH
        private const val AUTH_CHANGED = "请求授权已变更"
        private const val LINE_LIMIT = 262144L

        // Only a fixed category can leave the transport. Even error.type can echo arbitrary input.
        private fun safeReason(response: okhttp3.Response): String {
            val type = try {
                val body = CoreJson.parseToJsonElement(response.peekBody(4096).string()).jsonObject
                (body["error"] as? JsonObject)?.get("type")?.jsonPrimitive?.content
            } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
            return when (type) {
                "invalid_request_error", "authentication_error", "permission_error", "not_found_error",
                "rate_limit_error", "api_error", "overloaded_error" -> type
                else -> when (response.code) {
                    400 -> "bad request"
                    401, 403 -> "authorization"
                    429 -> "rate limited"
                    in 500..599 -> "service error"
                    else -> "request rejected"
                }
            }
        }

        fun supportsFlash(json: String): Boolean = runCatching {
            val root = CoreJson.parseToJsonElement(json) as? JsonObject ?: return@runCatching false
            val models = root["data"] as? JsonArray ?: return@runCatching false
            models.any {
                val model = it as? JsonObject ?: return@any false
                val id = (model["id"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                if (id != MODEL) return@any false
                when (val requirements = model["client_requirements"]) {
                    null, JsonNull -> true
                    is JsonObject -> !requirements.containsKey("deepseek-harness")
                    else -> false
                }
            }
        }.getOrDefault(false)

        fun messages(request: BrainRequest, effort: ReasoningEffort = ReasoningEffort.DEFAULT): String {
            require(request.eligibleForAccount())
            val turns = request.turns.filter { it.role != ChatRole.SYSTEM }.dropWhile { it.role != ChatRole.USER }
            require(turns.lastOrNull()?.role == ChatRole.USER)
            return buildJsonObject {
                put("model", MODEL)
                put("max_tokens", if (request.purpose == BrainPurpose.LIVE_VISION) 256 else 2048)
                val home = request.homeText && request.letterDestination.isEmpty()
                if (request.isVision || home && effort == ReasoningEffort.OFF) {
                    put("thinking", buildJsonObject { put("type", "disabled") })
                } else if (home && effort in setOf(ReasoningEffort.LOW, ReasoningEffort.MEDIUM, ReasoningEffort.HIGH)) {
                    put("thinking", buildJsonObject { put("type", "enabled") })
                }
                put("stream", true)
                put("system", request.turns.filter { it.role == ChatRole.SYSTEM }.joinToString("\n") { it.content })
                put("messages", buildJsonArray {
                    var start = 0
                    while (start < turns.size) {
                        val turn = turns[start]
                        var end = start + 1
                        while (end < turns.size && turns[end].role == turn.role) end++
                        add(buildJsonObject {
                            put("role", turn.role.name.lowercase())
                            // Eligible vision requests contain a single image-bearing user turn.
                            if (turn.images.isNotEmpty()) put("content", anthropicImageContent(turn))
                            else put("content", turns.subList(start, end).joinToString("\n\n") { it.content })
                        })
                        start = end
                    }
                })
            }.toString()
        }

        fun parseEvent(raw: String): BrainChunk? {
            val event = runCatching { CoreJson.parseToJsonElement(raw) as? JsonObject }.getOrNull()
                ?: return null
            return when ((event["type"] as? JsonPrimitive)?.takeIf { it.isString }?.content) {
                "content_block_delta" -> {
                    val delta = event["delta"] as? JsonObject ?: return null
                    if ((delta["type"] as? JsonPrimitive)?.takeIf { it.isString }?.content != "text_delta")
                        return null
                    val text = (delta["text"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                        ?: return null
                    BrainChunk.Token(text)
                }
                "message_stop" -> BrainChunk.Done
                "error" -> BrainChunk.Error(uiString(R.string.ui_seek_incomplete))
                else -> null
            }
        }
    }
}
