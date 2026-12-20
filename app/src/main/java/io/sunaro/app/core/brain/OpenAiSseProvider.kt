// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.brain

import io.sunaro.app.core.store.CoreHttp
import io.sunaro.app.core.store.CoreJson
import io.sunaro.app.core.store.SecretStore
import io.sunaro.app.core.store.awaitResponse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.sse.EventSource
import okhttp3.sse.EventSourceListener
import okhttp3.sse.EventSources
import java.util.concurrent.TimeUnit

/**
 * Lightweight OkHttp native SSE streaming client compatible with OpenAI `/chat/completions`,
 * including OpenAI Vision multimodal `image_url` payloads and optional dedicated vision model routing.
 */
class OpenAiSseProvider(
    private val configProvider: () -> BrainConfig,
    private val secretStore: SecretStore,
    private val visionConfigProvider: (() -> BrainConfig)? = null,
    private val profileCredentials: (() -> Pair<BrainConfig, String>)? = null
) : BrainProvider {

    override val mode: BrainMode = BrainMode.CLOUD

    private val client: OkHttpClient = CoreHttp.client(connectSec = 15, readSec = 60)
        .newBuilder().retryOnConnectionFailure(false).followRedirects(false).build()

    fun isPrimaryReady(): Boolean {
        val (cfg, key) = resolveCredentials(preferVision = false)
        return isConfigReady(cfg, key)
    }

    fun isVisionReady(): Boolean {
        val (cfg, key) = resolveCredentials(preferVision = true)
        return isConfigReady(cfg, key)
    }

    override fun visionTarget(): VisionTarget? {
        val (cfg, key) = resolveCredentials(preferVision = true)
        return if (isConfigReady(cfg, key)) VisionTarget.from(cfg) else null
    }

    override fun isReady(): Boolean = isPrimaryReady()
    override fun servesDeepSeek() = isPrimaryReady() && DeepSeekAccount.supportsWhale(configProvider())

    override fun stream(request: BrainRequest): Flow<BrainChunk> = callbackFlow {
        val (cfg, apiKey) = resolveCredentials(request.isVision)
        // Recheck the exact config used below, even if settings changed during routing.
        if (request.deepSeekOnly && (!DeepSeekAccount.supportsWhale(cfg) || request.wantsAccount ||
                request.purpose != BrainPurpose.CHAT || request.turns.any { it.images.isNotEmpty() })) {
            trySend(BrainChunk.Error("大肥鱼只连接 DeepSeek，请先登录或选择官方模型。"))
            close()
            return@callbackFlow
        }
        if (request.letterDestination.isNotEmpty() &&
            request.letterDestination != io.sunaro.app.core.letters.LetterTarget.api(cfg)?.id) {
            close(IllegalStateException("destination changed"))
            return@callbackFlow
        }
        if (request.isVision && (!request.validVisionTurn() ||
                request.approvedVision?.matches(VisionTarget.from(cfg)) != true)
        ) {
            trySend(BrainChunk.Error("视觉模型已变更，请重新确认"))
            close()
            return@callbackFlow
        }
        if (cfg.endpoint.isBlank() || cfg.model.isBlank() || apiKey.isBlank()) {
            trySend(BrainChunk.Error("云端大脑尚未配置完整的 Endpoint、Model 或 API Key"))
            close()
            return@callbackFlow
        }

        val parsedUrl = buildUrl(cfg.endpoint).toHttpUrlOrNull()
        if (parsedUrl == null) {
            trySend(BrainChunk.Error("云端大脑 Endpoint 地址格式无效，请检查是否以 http:// 或 https:// 开头"))
            close()
            return@callbackFlow
        }
        val payload = openAiPayload(request, cfg)

        val httpRequest = Request.Builder()
            .url(parsedUrl)
            .header("Accept", "text/event-stream")
            .header("Authorization", "Bearer $apiKey")
            .header("Content-Type", "application/json")
            .post(payload.toRequestBody(JSON_MEDIA_TYPE))
            .build()

        val connectDeadline = launch {
            delay(25_000L)
            trySend(BrainChunk.Error("模型连接超时，请检查网络后再试"))
            close()
        }
        val listener = object : EventSourceListener() {
            override fun onOpen(eventSource: EventSource, response: Response) {
                connectDeadline.cancel()
            }

            override fun onEvent(eventSource: EventSource, id: String?, type: String?, data: String) {
                val trimmed = data.trim()
                if (trimmed.isEmpty()) return
                if (trimmed == "[DONE]") {
                    trySend(BrainChunk.Done)
                    close()
                    return
                }
                val delta = extractDelta(trimmed)
                if (!delta.isNullOrEmpty()) {
                    if (!trySend(BrainChunk.Token(delta)).isSuccess) {
                        close(java.io.IOException("Response queue full"))
                        eventSource.cancel()
                    }
                }
            }

            override fun onClosed(eventSource: EventSource) {
                if (request.isVision) trySend(BrainChunk.Error("视觉回复中断，未自动重试"))
                else trySend(BrainChunk.Done)
                close()
            }

            override fun onFailure(eventSource: EventSource, t: Throwable?, response: Response?) {
                val detail = if (request.isVision) null else extractErrorMessage(response)
                val msg = formatHttpFailure(response?.code, if (request.isVision) null else t, detail)
                trySend(BrainChunk.Error(msg))
                close()
            }
        }

        val eventSource = EventSources.createFactory(client).newEventSource(httpRequest, listener)
        awaitClose {
            connectDeadline.cancel()
            eventSource.cancel()
        }
    }

    suspend fun testConnection(forVision: Boolean = false): BrainTestResult = withContext(Dispatchers.IO) {
        val (cfg, apiKey) = resolveCredentials(preferVision = forVision)
        if (cfg.endpoint.isBlank() || cfg.model.isBlank() || apiKey.isBlank()) {
            return@withContext BrainTestResult(
                ok = false,
                latencyMs = 0L,
                message = "请先填写完整的接口地址、模型名称与 API 密钥"
            )
        }
        val parsedUrl = buildUrl(cfg.endpoint).toHttpUrlOrNull()
            ?: return@withContext BrainTestResult(
                ok = false,
                latencyMs = 0L,
                message = "Endpoint 地址格式无效，请检查是否以 http:// 或 https:// 开头"
            )
        val probePayload = buildJsonObject {
            put("model", JsonPrimitive(cfg.model.trim()))
            put("stream", JsonPrimitive(false))
            put("max_tokens", JsonPrimitive(8))
            put(
                "messages",
                buildJsonArray {
                    add(
                        buildJsonObject {
                            put("role", JsonPrimitive("user"))
                            put("content", JsonPrimitive("hi"))
                        }
                    )
                }
            )
        }.toString()

        val req = Request.Builder()
            .url(parsedUrl)
            .header("Authorization", "Bearer $apiKey")
            .header("Content-Type", "application/json")
            .post(probePayload.toRequestBody(JSON_MEDIA_TYPE))
            .build()

        val start = System.currentTimeMillis()
        try {
            client.newCall(req).awaitResponse().use { resp ->
                val elapsed = System.currentTimeMillis() - start
                if (resp.isSuccessful) {
                    BrainTestResult(
                        ok = true,
                        latencyMs = elapsed,
                        httpCode = resp.code,
                        message = "连接成功（HTTP ${resp.code} · ${elapsed}ms）"
                    )
                } else {
                    BrainTestResult(
                        ok = false,
                        latencyMs = elapsed,
                        httpCode = resp.code,
                        message = formatHttpFailure(resp.code, null, extractErrorMessage(resp))
                    )
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (err: Throwable) {
            val elapsed = System.currentTimeMillis() - start
            BrainTestResult(
                ok = false,
                latencyMs = elapsed,
                message = formatHttpFailure(null, err)
            )
        }
    }

    private fun extractErrorMessage(response: Response?): String? {
        val raw = runCatching { response?.body?.string()?.take(512) }.getOrNull()?.trim().orEmpty()
        if (raw.isEmpty()) return null
        return runCatching {
            val obj = CoreJson.parseToJsonElement(raw).jsonObject
            val errObj = obj["error"]?.jsonObject
            (errObj?.get("message") as? JsonPrimitive)?.contentOrNull
                ?: (obj["message"] as? JsonPrimitive)?.contentOrNull
        }.getOrNull()?.take(120)
    }

    private fun formatHttpFailure(code: Int?, t: Throwable?, detail: String? = null): String {
        val base = when (code) {
            401, 403 -> "HTTP $code 鉴权失败，请检查 API 密钥或权限"
            404 -> "HTTP 404 接口地址或模型名称不存在"
            429 -> "HTTP 429 请求过于频繁或额度不足"
            in 500..599 -> "HTTP $code 云端服务端暂时异常"
            null -> when {
                t is java.net.UnknownHostException -> "无法解析模型服务域名，请检查网络和接口地址"
                t?.message?.contains("timeout", ignoreCase = true) == true -> "请求超时，请检查网络或接口地址"
                else -> t?.message?.takeIf { it.isNotBlank() } ?: "网络连接中断"
            }
            else -> "HTTP $code 请求失败"
        }
        return if (!detail.isNullOrBlank()) "$base（$detail）" else base
    }

    private fun resolveCredentials(preferVision: Boolean): Pair<BrainConfig, String> =
        profileCredentials?.invoke() ?: apiCredentials(configProvider, if (preferVision) visionConfigProvider else null, secretStore::get)

    private fun isConfigReady(cfg: BrainConfig, key: String?): Boolean =
        cfg.endpoint.isNotBlank() && cfg.model.isNotBlank() && !key.isNullOrBlank()

    private fun buildUrl(endpoint: String): String {
        val clean = endpoint.trim().trimEnd('/')
        return if (clean.endsWith("/chat/completions")) clean else "$clean/chat/completions"
    }

    private fun extractDelta(rawJson: String): String? {
        return runCatching {
            val root = CoreJson.parseToJsonElement(rawJson).jsonObject
            val choices = root["choices"] as? JsonArray ?: return null
            val first = choices.firstOrNull()?.jsonObject ?: return null
            val delta = first["delta"]?.jsonObject ?: return null
            val content = delta["content"] as? JsonPrimitive ?: return null
            content.contentOrNull
        }.getOrNull()
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}
