// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.voice

import io.sunaro.app.core.session.LiveRecording
import io.sunaro.app.core.store.CoreHttp
import io.sunaro.app.core.store.CoreJson
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString

/** OpenAI 官方 TTS 的 Realtime WebSocket 适配器；不包含任何第三方兼容逻辑。 */
internal class RealtimeTts(
    private val client: OkHttpClient = defaultClient()
) {
    /** 非流式调用：收集完整 PCM16 24kHz 单声道并封装 WAV，供现有 playSynthesizedBytes 链路使用。 */
    suspend fun synthesize(
        text: String,
        config: VoiceConfig,
        apiKey: String
    ): Result<Pair<ByteArray, String>> {
        if (VoiceEndpoints.ttsTransport(config) != VoiceTransport.OPENAI_REALTIME) {
            return Result.failure(IllegalArgumentException("当前 TTS 配置不是官方 OpenAI Realtime 接口"))
        }
        if (apiKey.isBlank()) {
            return Result.failure(IllegalStateException("未配置 TTS 密钥"))
        }
        if (apiKey.any { it.code !in 33..126 }) {
            return Result.failure(IllegalArgumentException("TTS 密钥格式无效"))
        }
        val spoken = VoiceLiveController.cleanForTts(text)
        if (spoken.isEmpty()) {
            return Result.failure(IllegalStateException("空白文本无需合成"))
        }
        val request = try {
            buildRequest(config, apiKey)
        } catch (t: Throwable) {
            return Result.failure(t)
        }
        return try {
            val pcm = withTimeoutOrNull(RESPONSE_TIMEOUT_MS) { exchange(spoken, config, request) }
                ?: return Result.failure(IOException("Realtime TTS 响应超时"))
            if (pcm.isEmpty()) {
                Result.failure(IOException("Realtime TTS 返回空音频"))
            } else {
                Result.success(wavFromPcm16(pcm) to "wav")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    /** 流式调用：收到音频帧即交给 playPcm，复用 SpokenPrefix/PcmCaptionClock/RecordedSpeech。 */
    suspend fun stream(
        text: String,
        config: VoiceConfig,
        apiKey: String,
        firstFrame: () -> Unit = {},
        caption: (String) -> Unit,
        recording: LiveRecording? = null
    ) = withContext(Dispatchers.IO) {
        require(VoiceEndpoints.ttsTransport(config) == VoiceTransport.OPENAI_REALTIME) {
            "仅官方 OpenAI 端点支持 Realtime 语音合成"
        }
        require(apiKey.isNotBlank()) { "未配置 TTS 密钥" }
        require(apiKey.all { it.code in 33..126 }) { "TTS 密钥格式无效" }
        val spoken = VoiceLiveController.cleanForTts(text)
        require(spoken.isNotEmpty()) { "空白文本无需合成" }

        val frames = Channel<ByteString>(96)
        val clock = PcmCaptionClock()
        val prefix = SpokenPrefix().apply { append(spoken, true) }
        val updates = inputEventsJson(spoken)
        val lock = Any()
        var finished = false
        var sessionReady = false
        var firstAudioSeen = false
        var totalBytes = 0L
        var socket: WebSocket? = null

        fun finish(error: IOException?) {
            synchronized(lock) {
                if (finished) return
                finished = true
            }
            if (error == null) {
                clock.finish()
                frames.close()
            } else {
                frames.close(error)
            }
        }

        fun fail(error: IOException) {
            val changed = synchronized(lock) {
                if (finished) false else {
                    finished = true
                    true
                }
            }
            if (!changed) return
            frames.close(error)
            runCatching { socket?.cancel() }
        }

        val listener = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                socket = webSocket
                if (!webSocket.send(sessionUpdateJson(config))) {
                    fail(IOException("无法发送语音会话配置"))
                }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                val root = parseEvent(text)
                val type = root?.let(::eventType)
                when (type) {
                    "session.created", "session.updated" -> {
                        val init = synchronized(lock) {
                            if (!sessionReady) {
                                sessionReady = true
                                true
                            } else false
                        }
                        if (init) {
                            for (event in updates) {
                                if (!webSocket.send(event)) {
                                    fail(IOException("无法发送语音合成请求"))
                                    return
                                }
                            }
                        }
                    }
                    "error" -> fail(IOException(extractErrorMessage(text) ?: "实时语音服务返回错误"))
                    "response.done" -> {
                        val responseError = responseFailure(root)
                        if (responseError != null) {
                            fail(IOException(responseError))
                        } else {
                            finish(null)
                            runCatching { webSocket.close(1000, "done") }
                        }
                    }
                    AUDIO_OUTPUT_DELTA, AUDIO_LEGACY_DELTA -> {
                        val pcm = decodePcmDelta(text)
                        if (pcm == null) {
                            fail(IOException("语音音频帧无效"))
                            return
                        }
                        if (pcm.isEmpty()) return
                        var overflow = false
                        val accepted = synchronized(lock) {
                            if (finished) return
                            if (totalBytes + pcm.size > MAX_AUDIO_BYTES) {
                                overflow = true
                                false
                            } else {
                                totalBytes += pcm.size
                                true
                            }
                        }
                        if (overflow) {
                            fail(IOException("语音音频超出大小上限"))
                            return
                        }
                        if (!accepted) return
                        if (!firstAudioSeen) {
                            synchronized(lock) {
                                if (!firstAudioSeen) {
                                    firstAudioSeen = true
                                    firstFrame()
                                }
                            }
                        }
                        val chunk = pcm.toByteString()
                        clock.feed(chunk)
                        if (!frames.trySend(chunk).isSuccess) {
                            fail(IOException("语音播放已取消"))
                            return
                        }
                    }
                    null -> fail(IOException("语音事件格式无效"))
                    else -> Unit
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                val code = response?.code
                runCatching { response?.close() }
                val failure = when {
                    t is java.net.UnknownHostException -> IOException("无法解析语音服务域名", t)
                    code == null -> IOException("语音连接中断", t)
                    else -> IOException("语音连接失败: HTTP $code")
                }
                fail(failure)
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                finish(IOException("语音连接已关闭"))
            }
        }
        socket = client.newWebSocket(buildRequest(config, apiKey), listener)
        try {
            playPcm(frames, prefix, clock, recording, caption = caption)
        } finally {
            synchronized(lock) { finished = true }
            runCatching { socket?.cancel() }
            frames.cancel()
        }
    }

    private suspend fun exchange(spoken: String, config: VoiceConfig, request: Request): ByteArray =
        suspendCancellableCoroutine { cont ->
            val output = ByteArrayOutputStream()
            val updates = inputEventsJson(spoken)
            val lock = Any()
            var finished = false
            var sessionReady = false
            var socket: WebSocket? = null

            fun fail(error: IOException) {
                val changed = synchronized(lock) {
                    if (finished) false else {
                        finished = true
                        true
                    }
                }
                if (!changed) return
                runCatching { socket?.cancel() }
                if (cont.isActive) cont.resumeWith(Result.failure(error))
            }

            fun complete() {
                val pcm: ByteArray
                synchronized(lock) {
                    if (finished) return
                    finished = true
                    pcm = output.toByteArray()
                }
                runCatching { socket?.close(1000, "done") }
                if (cont.isActive) cont.resumeWith(Result.success(pcm))
            }

            val listener = object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    socket = webSocket
                    if (!webSocket.send(sessionUpdateJson(config))) {
                        fail(IOException("无法发送语音会话配置"))
                    }
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    val root = parseEvent(text) ?: run {
                        fail(IOException("语音事件格式无效"))
                        return
                    }
                    when (eventType(root)) {
                        "session.created", "session.updated" -> {
                            val init = synchronized(lock) {
                                if (!sessionReady) {
                                    sessionReady = true
                                    true
                                } else false
                            }
                            if (init) {
                                for (event in updates) {
                                    if (!webSocket.send(event)) {
                                        fail(IOException("无法发送语音合成请求"))
                                        return
                                    }
                                }
                            }
                        }
                        "error" -> fail(IOException(extractErrorMessage(text) ?: "实时语音服务返回错误"))
                        "response.done" -> {
                            val responseError = responseFailure(root)
                            if (responseError != null) fail(IOException(responseError)) else complete()
                        }
                        AUDIO_OUTPUT_DELTA, AUDIO_LEGACY_DELTA -> {
                            val pcm = decodePcmDelta(text)
                            if (pcm == null) {
                                fail(IOException("语音音频帧无效"))
                                return
                            }
                            if (pcm.isEmpty()) return
                            var overflow = false
                            synchronized(lock) {
                                if (finished) return
                                if (output.size().toLong() + pcm.size > MAX_AUDIO_BYTES) {
                                    overflow = true
                                } else {
                                    output.write(pcm)
                                }
                            }
                            if (overflow) fail(IOException("语音音频超出大小上限"))
                        }
                        else -> Unit
                    }
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    val code = response?.code
                    runCatching { response?.close() }
                    val failure = when {
                        t is java.net.UnknownHostException -> IOException("无法解析语音服务域名", t)
                        code == null -> IOException("语音连接中断", t)
                        else -> IOException("语音连接失败: HTTP $code")
                    }
                    fail(failure)
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    fail(IOException("语音连接已关闭"))
                }
            }
            socket = client.newWebSocket(request, listener)
            cont.invokeOnCancellation {
                runCatching { socket?.cancel() }
            }
        }

    fun requestUrl(config: VoiceConfig): HttpUrl = VoiceEndpoints.realtimeHttpRequestUrl(config)

    fun sessionUpdateJson(config: VoiceConfig): String = VoiceEndpoints.realtimeSessionUpdate(config)

    fun inputEventsJson(text: String): List<String> = VoiceEndpoints.realtimeInputEvents(text)

    internal fun buildRequest(config: VoiceConfig, apiKey: String): Request {
        require(VoiceEndpoints.ttsTransport(config) == VoiceTransport.OPENAI_REALTIME) {
            "仅官方 OpenAI 端点支持 Realtime 语音合成"
        }
        val url = requestUrl(config)
        check(
            url.isHttps &&
                url.host.equals("api.openai.com", ignoreCase = true) &&
                url.encodedPath == VoiceEndpoints.OPENAI_REALTIME_PATH
        ) { "Realtime TTS 地址异常" }
        return Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $apiKey")
            .header("OpenAI-Beta", "realtime=v1")
            .build()
    }

    companion object {
        const val MAX_AUDIO_BYTES = 4 * 1024 * 1024
        const val SAMPLE_RATE = 24000
        const val CHANNELS = 1
        const val BITS_PER_SAMPLE = 16

        internal const val EVENT_DONE = "response.done"
        internal const val EVENT_ERROR = "error"
        internal const val AUDIO_OUTPUT_DELTA = "response.output_audio.delta"
        internal const val AUDIO_LEGACY_DELTA = "response.audio.delta"
        internal val AUDIO_DELTA_EVENTS = setOf(AUDIO_OUTPUT_DELTA, AUDIO_LEGACY_DELTA)

        private const val RESPONSE_TIMEOUT_MS = 45_000L
        private val BEARER_PATTERN = Regex("(?i)bearer\\s+\\S+")
        private val SK_PATTERN = Regex("(?i)sk-[A-Za-z0-9_-]{6,}")
        private val API_KEY_FIELD = Regex("(?i)(api[_-]?key[\"']?\\s*[:=]\\s*[\"']?)([^\\s\"',}]+)")

        internal fun defaultClient(): OkHttpClient =
            CoreHttp.client(connectSec = 15, readSec = 45)
                .newBuilder()
                .retryOnConnectionFailure(false)
                .followRedirects(false)
                .followSslRedirects(false)
                .readTimeout(45, TimeUnit.SECONDS)
                .build()

        fun decodePcmDelta(eventJson: String): ByteArray? {
            val root = parseEvent(eventJson) ?: return null
            val type = eventType(root) ?: return null
            if (type !in AUDIO_DELTA_EVENTS) return null
            val delta = (root["delta"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull ?: return null
            if (delta.isEmpty()) return ByteArray(0)
            val pcm = runCatching { Base64.getDecoder().decode(delta) }.getOrNull() ?: return null
            if (pcm.size % 2 != 0) return null
            return pcm
        }

        fun isTerminalEvent(eventJson: String): Boolean {
            val root = parseEvent(eventJson) ?: return false
            return eventType(root) == EVENT_DONE
        }

        fun extractErrorMessage(eventJson: String): String? {
            val root = parseEvent(eventJson) ?: return null
            if (eventType(root) != EVENT_ERROR) return null
            val detail = root["error"]
            val message = when (detail) {
                is JsonObject -> (detail["message"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
                    ?: (detail["code"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
                is JsonPrimitive -> detail.takeIf { it.isString }?.contentOrNull
                else -> null
            } ?: (root["message"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
                ?: "实时语音服务返回错误"
            return sanitizeErrorMessage(message)
        }

        fun wavFromPcm16(pcm: ByteArray): ByteArray {
            require(pcm.size % 2 == 0) { "PCM16 音频帧长度必须为偶数" }
            val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
                .put("RIFF".toByteArray(Charsets.US_ASCII))
                .putInt(36 + pcm.size)
                .put("WAVE".toByteArray(Charsets.US_ASCII))
                .put("fmt ".toByteArray(Charsets.US_ASCII))
                .putInt(16)
                .putShort(1)
                .putShort(CHANNELS.toShort())
                .putInt(SAMPLE_RATE)
                .putInt(SAMPLE_RATE * CHANNELS * (BITS_PER_SAMPLE / 8))
                .putShort((CHANNELS * (BITS_PER_SAMPLE / 8)).toShort())
                .putShort(BITS_PER_SAMPLE.toShort())
                .put("data".toByteArray(Charsets.US_ASCII))
                .putInt(pcm.size)
            return header.array() + pcm
        }

        fun wrapPcmAsWav(pcm: ByteArray): ByteArray = wavFromPcm16(pcm)

        private fun parseEvent(eventJson: String): JsonObject? =
            runCatching { CoreJson.parseToJsonElement(eventJson).jsonObject }.getOrNull()

        private fun eventType(root: JsonObject): String? =
            (root["type"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

        private fun responseFailure(root: JsonObject): String? {
            val response = root["response"] as? JsonObject ?: return null
            val status = (response["status"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
            if (status != "failed" && status != "cancelled") return null
            val details = response["status_details"] as? JsonObject
            val error = details?.get("error") as? JsonObject
            val message = (error?.get("message") as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
            return sanitizeErrorMessage(message ?: "语音合成失败")
        }

        private fun sanitizeErrorMessage(raw: String): String {
            val cleaned = raw
                .replace(BEARER_PATTERN, "Bearer [redacted]")
                .replace(SK_PATTERN, "[redacted]")
                .replace(API_KEY_FIELD) { match -> match.groupValues[1] + "[redacted]" }
                .replace(Regex("\\s+"), " ")
                .trim()
            val fallback = cleaned.ifEmpty { "实时语音服务返回错误" }
            if (fallback.length <= 160) return fallback
            var end = 160
            if (fallback[end - 1].isHighSurrogate()) end--
            val cut = fallback.substring(0, end).trimEnd()
            return cut.ifEmpty { "实时语音服务返回错误" }
        }
    }
}

/** Accumulates Realtime PCM16 deltas and enforces even-length framing and the byte cap. */
internal class RealtimeAudioCollector(
    private val maxBytes: Int = RealtimeTts.MAX_AUDIO_BYTES
) {
    init {
        require(maxBytes >= 0) { "maxBytes must be non-negative" }
    }

    private val pcm = ByteArrayOutputStream()

    var finished: Boolean = false
        private set

    fun pcmBytes(): ByteArray = pcm.toByteArray()

    fun accept(eventJson: String): Boolean {
        if (finished) return true
        val root = runCatching { CoreJson.parseToJsonElement(eventJson).jsonObject }.getOrNull() ?: return false
        val type = (root["type"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull ?: return false
        when (type) {
            in RealtimeTts.AUDIO_DELTA_EVENTS -> {
                val decoded = RealtimeTts.decodePcmDelta(eventJson)
                    ?: throw IOException("Realtime TTS 音频数据无效")
                if (decoded.isEmpty()) return false
                if (decoded.size > maxBytes - pcm.size()) {
                    throw IOException("Realtime TTS 音频超过大小上限")
                }
                pcm.write(decoded)
            }
            RealtimeTts.EVENT_DONE -> {
                val response = root["response"] as? JsonObject
                val status = (response?.get("status") as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
                if (status != null && status != "completed") {
                    throw IOException("Realtime TTS 合成未完成: $status")
                }
                finished = true
            }
            RealtimeTts.EVENT_ERROR -> {
                throw IOException(RealtimeTts.extractErrorMessage(eventJson) ?: "实时语音服务返回错误")
            }
        }
        return finished
    }
}
