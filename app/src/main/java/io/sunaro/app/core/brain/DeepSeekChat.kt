// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.brain

import io.sunaro.app.core.letters.LetterTarget
import io.sunaro.app.core.privacy.OutboundPrivacyGateway
import io.sunaro.app.core.store.CoreJson
import io.sunaro.app.core.store.SecretStore
import io.sunaro.app.core.store.awaitResponse
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.serialization.json.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

internal class DeepSeekChat(
    secrets: SecretStore,
    private val homeEffort: () -> ReasoningEffort = { ReasoningEffort.DEFAULT },
    resetUses: () -> Unit = {}
) : BrainProvider {
    private val active = ConcurrentHashMap.newKeySet<okhttp3.Call>()
    val session = DeepSeekSession(StoredGrant(secrets), resetUses, cancelCalls = {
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
        check(isReady())
        if (request.isVision) check(request.approvedVision?.matches(visionTarget()) == true)
        val safeRequest = OutboundPrivacyGateway.redactRequest(request)
        val json = messages(safeRequest, homeEffort())
        val grant = checkNotNull(session.current(epoch))
        val req = DeepSeekBrowser.request("https://api.deepseek.com/anthropic/v1/messages".toHttpUrl(), grant)
            .header("anthropic-version", "2023-06-01")
            .header("Accept", "text/event-stream")
            .post(json.toRequestBody("application/json".toMediaType())).build()
        val call = DeepSeekBrowser.client.newCall(req)
        active.add(call)
        val cancel = currentCoroutineContext().job
        val guard = CoroutineScope(currentCoroutineContext()).launch(start = CoroutineStart.UNDISPATCHED) {
            try { awaitCancellation() } finally { call.cancel() }
        }
        try {
            check(call in active && session.current(epoch) == grant)
            if (request.isVision) check(request.approvedVision?.matches(visionTarget()) == true)
            val dispatch = currentCoroutineContext()[ProfileDispatch]
            val result = if (dispatch == null) call.awaitResponse() else call.awaitResponse { enqueue ->
                dispatch.submit(LetterTarget.ACCOUNT, enqueue) != null
            }
            result.use { response ->
                if (response.code == 401) {
                    session.expire(epoch)
                    emit(BrainChunk.Error("DeepSeek 授权已过期，请重新登录"))
                    return@flow
                }
                if (!response.isSuccessful) {
                    emit(BrainChunk.Error("DeepSeek 账号请求失败（HTTP ${response.code}），未自动切换密钥"))
                    return@flow
                }
                val source = checkNotNull(response.body).source()
                var received = false
                while (true) {
                    cancel.ensureActive()
                    val line = source.readUtf8LineStrict(262144)
                    if (!line.startsWith("data:")) continue
                    val chunk = parseEvent(line.drop(5).trim()) ?: continue
                    if (call !in active) return@flow
                    if (chunk is BrainChunk.Token) received = true
                    if (chunk == BrainChunk.Done && !received) throw IOException()
                    emit(chunk)
                    if (chunk == BrainChunk.Done || chunk is BrainChunk.Error) return@flow
                }
            }
        } finally {
            active.remove(call)
            guard.cancel()
            call.cancel()
        }
    }.catch { emit(BrainChunk.Error("DeepSeek 账号对话中断，请检查网络和授权")) }.flowOn(Dispatchers.IO)

    companion object {
        private const val MODEL = VisionTarget.FLASH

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
                } else if (home && effort != ReasoningEffort.DEFAULT) {
                    val level = when (effort) {
                        ReasoningEffort.LOW -> "low"
                        ReasoningEffort.MEDIUM -> "high"
                        ReasoningEffort.HIGH -> "max"
                        else -> error("Unexpected thinking level")
                    }
                    put("thinking", buildJsonObject { put("type", "enabled") })
                    put("output_config", buildJsonObject { put("effort", level) })
                }
                put("stream", true)
                put("system", request.turns.filter { it.role == ChatRole.SYSTEM }.joinToString("\n") { it.content })
                put("messages", buildJsonArray {
                    turns.forEach { turn -> add(buildJsonObject {
                        put("role", turn.role.name.lowercase())
                        if (turn.images.isEmpty()) put("content", turn.content)
                        else put("content", anthropicImageContent(turn))
                    }) }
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
                "error" -> BrainChunk.Error("DeepSeek 账号服务未完成本次请求")
                else -> null
            }
        }
    }
}
