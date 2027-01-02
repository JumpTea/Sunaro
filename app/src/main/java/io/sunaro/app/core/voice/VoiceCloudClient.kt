// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.voice

import io.sunaro.app.core.session.LiveRecording
import io.sunaro.app.core.store.CoreHttp
import io.sunaro.app.core.store.CoreJson
import io.sunaro.app.core.store.SecretStore
import io.sunaro.app.core.store.awaitResponse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * Multi-vendor cloud ASR & TTS client:
 * - DeepSeek official tool endpoints (`/v1/tools/asr` & `/v1/tools/tts`, default)
 * - Official OpenAI Realtime WebSocket TTS (`/v1/realtime`)
 * - Third-party OpenAI-compatible `/audio/transcriptions` & `/audio/speech`
 */
class VoiceCloudClient internal constructor(
    private val secretStore: SecretStore,
    private val brainEndpoint: () -> String,
    private val realtimeTts: RealtimeTts = RealtimeTts()
) {
    constructor(secretStore: SecretStore, brainEndpoint: () -> String) : this(secretStore, brainEndpoint, RealtimeTts())
    private val client: OkHttpClient = CoreHttp.client(connectSec = 15, readSec = 45)
        .newBuilder().retryOnConnectionFailure(false).followRedirects(false).build()

    private fun voiceKey(channel: VoiceChannel, config: VoiceConfig): String {
        val endpoint = channel.origin(config) ?: return ""
        channel.dedicated(config, secretStore.get(channel.slot))?.let { return it }
        val primary = brainEndpoint()
        if (!CoreHttp.sameSecureOrigin(primary, endpoint)) return ""
        val key = secretStore.get(SecretStore.KEY_BRAIN_API).orEmpty()
        return if (brainEndpoint() == primary) key else ""
    }

    fun resolveAsrKey(config: VoiceConfig) = voiceKey(VoiceChannel.LISTEN, config)
    fun resolveTtsKey(config: VoiceConfig) = voiceKey(VoiceChannel.SPEAK, config)

    suspend fun transcribe(wavBytes: ByteArray, config: VoiceConfig): Result<String> = withContext(Dispatchers.IO) {
        val key = resolveAsrKey(config)
        if (key.isBlank()) {
            return@withContext Result.failure(IllegalStateException("未配置 ASR 密钥"))
        }
        val url = resolveAsrUrl(config)
        if (!isValidHttpUrl(url)) {
            return@withContext Result.failure(IllegalArgumentException("语音接口地址格式无效，请以 http:// 或 https:// 开头"))
        }
        val multipartBuilder = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart(
                name = "file",
                filename = "speech.wav",
                body = wavBytes.toRequestBody(WAV_MEDIA_TYPE)
            )
        if (config.asrVendor == VoiceVendor.OPENAI_COMPAT) {
            multipartBuilder.addFormDataPart("model", config.asrModel.ifBlank { "whisper-1" })
        }

        return@withContext try {
            val req = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer $key")
                .post(multipartBuilder.build())
                .build()
            val text = client.newCall(req).awaitResponse().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    error(extractHttpError("ASR", resp.code, body))
                }
                val root = CoreJson.parseToJsonElement(body).jsonObject
                val recognized = root["text"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                if (recognized.isEmpty()) throw NoSpeechDetected("未识别到有效语音")
                recognized
            }
            Result.success(text)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    suspend fun synthesize(text: String, config: VoiceConfig): Result<Pair<ByteArray, String>> = withContext(Dispatchers.IO) {
        val transport = VoiceEndpoints.ttsTransport(config)
        if (transport == VoiceTransport.SYSTEM_NATIVE) {
            return@withContext Result.failure(IllegalStateException("系统原生语音不通过云端合成"))
        }
        val key = resolveTtsKey(config)
        if (key.isBlank()) {
            return@withContext Result.failure(IllegalStateException("未配置 TTS 密钥"))
        }
        val cleanText = text.trim()
        if (cleanText.isEmpty()) {
            return@withContext Result.failure(IllegalStateException("空白文本无需合成"))
        }
        if (transport == VoiceTransport.OPENAI_REALTIME) {
            // Official OpenAI TTS must use the Realtime WebSocket, never /audio/speech.
            return@withContext realtimeTts.synthesize(cleanText, config, key)
        }

        val url = resolveTtsUrl(config)
        if (!isValidHttpUrl(url)) {
            return@withContext Result.failure(IllegalArgumentException("语音接口地址格式无效，请以 http:// 或 https:// 开头"))
        }
        val (payloadJson, ext) = if (transport == VoiceTransport.DEEPSEEK_TOOL) {
            val json = buildJsonObject {
                put("text", JsonPrimitive(cleanText))
                put("voice_id", JsonPrimitive(config.ttsVoice.ifBlank { "stella" }))
                put("format", JsonPrimitive("wav"))
                put("filter_markdown", JsonPrimitive(true))
            }.toString()
            json to "wav"
        } else {
            val json = buildJsonObject {
                put("model", JsonPrimitive(config.ttsModel.ifBlank { "tts-1" }))
                put("input", JsonPrimitive(cleanText))
                put("voice", JsonPrimitive(config.ttsVoice.ifBlank { "nova" }))
                put("response_format", JsonPrimitive("mp3"))
            }.toString()
            json to "mp3"
        }

        return@withContext try {
            val req = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer $key")
                .header("Content-Type", "application/json")
                .post(payloadJson.toRequestBody(JSON_MEDIA_TYPE))
                .build()
            val result = client.newCall(req).awaitResponse().use { resp ->
                if (!resp.isSuccessful) {
                    val errBody = resp.body?.string().orEmpty()
                    error(extractHttpError("TTS", resp.code, errBody))
                }
                val contentType = resp.header("Content-Type")
                    ?.substringBefore(';')?.trim()?.lowercase().orEmpty()
                if (contentType.startsWith("application/json") ||
                    contentType.endsWith("+json") ||
                    contentType.startsWith("text/")
                ) {
                    val errText = resp.body?.string()?.trim()?.safeTakeChars(120).orEmpty()
                    error("TTS 返回非音频响应: $errText")
                }
                val rawBytes = resp.body?.bytes() ?: ByteArray(0)
                if (rawBytes.isEmpty()) error("TTS 返回空音频")
                if (contentType.isEmpty() && looksLikeJsonObject(rawBytes)) {
                    val errText = String(rawBytes, Charsets.UTF_8).trim().safeTakeChars(120)
                    error("TTS 返回非音频响应: $errText")
                }
                val finalBytes = if (ext == "wav") {
                    if (!isValidWavHeader(rawBytes)) {
                        error("TTS WAV 格式异常")
                    }
                    patchStreamedWavHeader(rawBytes)
                } else {
                    rawBytes
                }
                finalBytes to ext
            }
            Result.success(result)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    /** 新流式入口：仅处理官方 OpenAI Realtime；DeepSeek 继续保留 streamDeepSeek。 */
    internal suspend fun streamOpenAiRealtime(
        text: String,
        config: VoiceConfig,
        firstFrame: () -> Unit = {},
        caption: (String) -> Unit,
        recording: LiveRecording? = null
    ): Boolean {
        if (VoiceEndpoints.ttsTransport(config) != VoiceTransport.OPENAI_REALTIME) return false
        val key = resolveTtsKey(config)
        if (key.isBlank()) return false
        val spoken = VoiceLiveController.cleanForTts(text)
        if (spoken.isEmpty()) return false
        return try {
            realtimeTts.stream(spoken, config, key, firstFrame, caption, recording)
            true
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            false
        }
    }

    private fun isValidHttpUrl(url: String): Boolean {
        val parsed = url.toHttpUrlOrNull() ?: return false
        return parsed.scheme == "http" || parsed.scheme == "https"
    }

    private fun extractHttpError(tag: String, code: Int, rawBody: String): String {
        val detail = runCatching {
            val obj = CoreJson.parseToJsonElement(rawBody).jsonObject
            val errObj = obj["error"]?.jsonObject
            (errObj?.get("message") as? JsonPrimitive)?.contentOrNull
                ?: (obj["message"] as? JsonPrimitive)?.contentOrNull
        }.getOrNull()?.trim()?.safeTakeChars(100)
        return if (!detail.isNullOrBlank()) "$tag HTTP $code: $detail" else "$tag HTTP $code"
    }

    internal fun resolveAsrUrl(config: VoiceConfig) = VoiceChannel.LISTEN.url(config)
    internal fun resolveTtsUrl(config: VoiceConfig) = VoiceChannel.SPEAK.url(config)

    companion object {
        private val WAV_MEDIA_TYPE = "audio/wav".toMediaType()
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        internal fun isValidWavHeader(bytes: ByteArray): Boolean {
            if (bytes.size < 44) return false
            return bytes[0] == 'R'.code.toByte() &&
                bytes[1] == 'I'.code.toByte() &&
                bytes[2] == 'F'.code.toByte() &&
                bytes[3] == 'F'.code.toByte() &&
                bytes[8] == 'W'.code.toByte() &&
                bytes[9] == 'A'.code.toByte() &&
                bytes[10] == 'V'.code.toByte() &&
                bytes[11] == 'E'.code.toByte()
        }

        internal fun patchStreamedWavHeader(raw: ByteArray): ByteArray {
            val bytes = raw.copyOf()
            if (bytes.size < 8) return bytes
            val expectedRiffSize = bytes.size - 8
            val currentRiffSize = readIntLE(bytes, 4)
            if (currentRiffSize <= 0 || currentRiffSize != expectedRiffSize) {
                writeIntLE(bytes, 4, expectedRiffSize)
            }

            var pos = 12
            while (pos + 8 <= bytes.size) {
                val id = String(bytes, pos, 4, Charsets.US_ASCII)
                val chunkSize = readIntLE(bytes, pos + 4)
                if (id == "data") {
                    val actualDataSize = bytes.size - (pos + 8)
                    if (chunkSize <= 0 || chunkSize > actualDataSize || chunkSize != actualDataSize) {
                        writeIntLE(bytes, pos + 4, actualDataSize)
                    }
                    break
                }
                if (chunkSize < 0) break
                val nextPos = pos.toLong() + 8L + chunkSize.toLong() + (chunkSize and 1).toLong()
                if (nextPos <= pos.toLong() || nextPos > bytes.size.toLong()) break
                pos = nextPos.toInt()
            }
            return bytes
        }

        private fun readIntLE(src: ByteArray, offset: Int): Int {
            return (src[offset].toInt() and 0xFF) or
                ((src[offset + 1].toInt() and 0xFF) shl 8) or
                ((src[offset + 2].toInt() and 0xFF) shl 16) or
                ((src[offset + 3].toInt() and 0xFF) shl 24)
        }

        private fun writeIntLE(dst: ByteArray, offset: Int, value: Int) {
            dst[offset] = (value and 0xFF).toByte()
            dst[offset + 1] = ((value ushr 8) and 0xFF).toByte()
            dst[offset + 2] = ((value ushr 16) and 0xFF).toByte()
            dst[offset + 3] = ((value ushr 24) and 0xFF).toByte()
        }
    }
}

private fun String.safeTakeChars(max: Int): String {
    if (length <= max) return this
    var end = max
    if (end > 0 && this[end - 1].code in 0xD800..0xDBFF && this[end].code in 0xDC00..0xDFFF) {
        end--
    }
    return substring(0, end)
}

private fun looksLikeJsonObject(bytes: ByteArray): Boolean {
    for (b in bytes) {
        val c = b.toInt() and 0xFF
        if (c == 0x20 || c == 0x09 || c == 0x0A || c == 0x0D) continue
        return c == '{'.code
    }
    return false
}
