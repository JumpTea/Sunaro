// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.live

import java.util.Base64
import java.util.concurrent.atomic.AtomicLong
import kotlinx.serialization.json.*
import okio.ByteString
import okio.ByteString.Companion.decodeBase64

internal enum class LiveSocket(val model: String) {
    OMNI("qwen3.8-omni-flash-realtime"),
    ASR("qwen3-asr-flash-realtime")
}

internal enum class LiveRegion(val location: String) {
    BEIJING("cn-beijing"), SINGAPORE("ap-southeast-1")
}

/** Never infer a media destination from a text, ASR, TTS or provider account key. */
internal data class LiveEndpoint(val workspace: String, val region: LiveRegion) {
    init { require(workspace.matches(Regex("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?"))) }
    val host get() = "$workspace." + region.location + ".maas.aliyuncs.com"
    fun url(stream: LiveSocket) = "wss://$host/api-ws/v1/realtime?model=" + stream.model
    val completionUrl get() = "https://$host/compatible-mode/v1/chat/completions"

    private fun acceptable(key: String) = key.length in 1..512 && key.all { it.code in 33..126 }
    fun bound(key: String): String {
        require(acceptable(key))
        return "$host\n$key"
    }
    fun readKey(stored: String?) = stored?.takeIf { it.startsWith("$host\n") }
        ?.substringAfter('\n')?.takeIf(::acceptable)
    override fun toString() = "LiveEndpoint($region)"
}

internal sealed interface LiveEvent {
    data object Ready : LiveEvent
    data class RecognitionReady(val generation: Long) : LiveEvent
    data class Fault(val reason: Reason) : LiveEvent {
        enum class Reason { NETWORK, AUTHORIZATION, INCOMPATIBLE, OVERLOAD, AUDIO, RECOGNITION, PROTOCOL, FOCUS }
    }
    data class Onset(val id: String) : LiveEvent
    data class Preview(val id: String, val text: String) : LiveEvent {
        override fun toString() = "Preview(redacted)"
    }
    data class Boundary(val id: String) : LiveEvent
    data class InputAccepted(val id: String) : LiveEvent
    data class Transcribed(val id: String, val text: String) : LiveEvent {
        override fun toString() = "Transcribed(redacted)"
    }
    data class Created(val id: String) : LiveEvent
    data class Pcm(val id: String, val bytes: ByteString) : LiveEvent {
        override fun toString() = "Pcm(" + bytes.size + ")"
    }
    data class Caption(val id: String, val text: String, val final: Boolean = false) : LiveEvent {
        override fun toString() = "Caption(redacted)"
    }
    data class Done(val id: String, val success: Boolean) : LiveEvent
}

/**
 * Native Omni video and raw 16 kHz mono audio run concurrently. Only the
 * independent ASR stream uses automatic VAD. Its speech_started events never
 * reach the model's cancellation path. Manual commit keeps the old response
 * audible until the client has a complete, final user turn.
 */
internal class OmniProtocol(private val instructions: String, private val voice: String) {
    private val handshakes = mutableSetOf<LiveSocket>()
    private val nextId = AtomicLong()
    val ready get() = handshakes.size == LiveSocket.entries.size
    @Synchronized fun resetRecognition() { handshakes.remove(LiveSocket.ASR) }

    private fun message(type: String, content: JsonObjectBuilder.() -> Unit = {}) =
        buildJsonObject {
            put("event_id", "evt_" + nextId.incrementAndGet())
            put("type", type)
            content()
        }.toString()

    fun setup(stream: LiveSocket) = message("session.update") {
        putJsonObject("session") {
            when (stream) {
                LiveSocket.ASR -> {
                    put("input_audio_format", "pcm")
                    put("sample_rate", 16_000)
                    putJsonObject("turn_detection") {
                        put("type", "server_vad")
                        put("threshold", 0.2)
                        put("silence_duration_ms", 440)
                    }
                }
                LiveSocket.OMNI -> {
                    putJsonArray("modalities") { add("text"); add("audio") }
                    putJsonObject("audio") {
                        putJsonObject("input") {
                            putJsonObject("format") {
                                put("type", "pcm")
                                put("sample_rate", 16_000)
                                put("channels", 1)
                                put("sample_format", "s16le")
                            }
                        }
                        putJsonObject("output") {
                            putJsonObject("format") {
                                put("type", "pcm")
                                put("sample_rate", 24_000)
                            }
                            put("voice", voice)
                        }
                    }
                    put("turn_detection", JsonNull)
                    put("instructions", instructions)
                }
            }
        }
    }

    fun audio(pcm: ByteArray) = message("input_audio_buffer.append") {
        require(pcm.isNotEmpty() && pcm.size % 2 == 0)
        put("audio", Base64.getEncoder().encodeToString(pcm))
    }

    fun image(base64: String) = message("input_image_buffer.append") {
        require(base64.length in 1..MAX_IMAGE_CHARS)
        put("image", base64)
    }

    fun cancel() = message("response.cancel")
    fun clear() = message("input_audio_buffer.clear")
    fun commit() = message("input_audio_buffer.commit")
    fun respond() = message("response.create")

    @Synchronized
    fun receive(stream: LiveSocket, raw: String): LiveEvent? {
        if (raw.length > 2 * 1024 * 1024) return LiveEvent.Fault(LiveEvent.Fault.Reason.OVERLOAD)
        return try {
            val event = Json.parseToJsonElement(raw).jsonObject
            when (val type = event.value("type")) {
                "session.updated" -> {
                    val session = event.getValue("session").jsonObject
                    if (!compatible(stream, session)) return LiveEvent.Fault(LiveEvent.Fault.Reason.INCOMPATIBLE)
                    if (handshakes.add(stream) && ready) LiveEvent.Ready else null
                }
                "error" -> {
                    val code = event["error"]?.jsonObject?.value("code").orEmpty()
                        .take(128).lowercase().filter(Char::isLetterOrDigit)
                    LiveEvent.Fault(when {
                        "auth" in code || "apikey" in code || "forbidden" in code ||
                            code == "401" || code == "403" -> LiveEvent.Fault.Reason.AUTHORIZATION
                        "limit" in code || "quota" in code || "throttl" in code ||
                            code == "429" -> LiveEvent.Fault.Reason.OVERLOAD
                        "parameter" in code || "model" in code -> LiveEvent.Fault.Reason.INCOMPATIBLE
                        else -> LiveEvent.Fault.Reason.PROTOCOL
                    })
                }
                else -> if (stream == LiveSocket.ASR) recognition(event, type) else output(event, type)
            }
        } catch (_: Exception) {
            LiveEvent.Fault(LiveEvent.Fault.Reason.PROTOCOL)
        }
    }

    private fun compatible(stream: LiveSocket, session: JsonObject): Boolean {
        val vad = session["turn_detection"]
        if (stream == LiveSocket.ASR) return vad is JsonObject && vad.value("type") == "server_vad" &&
            session.matches("sample_rate", "16000") && session.matches("input_audio_format", "pcm")
        val outputs = session["modalities"] as? JsonArray ?: return false
        val audio = session["audio"] as? JsonObject
        fun pcm(side: String, rate: Int): Boolean {
            val format = (audio?.get(side) as? JsonObject)?.get("format") as? JsonObject
            return session.matches(side + "_audio_format", "pcm") && (format == null ||
                format.matches("type", "pcm") && format.matches("sample_rate", rate.toString()) &&
                format.matches("channels", "1") && format.matches("sample_format", "s16le"))
        }
        return vad == JsonNull && JsonPrimitive("audio") in outputs && JsonPrimitive("text") in outputs &&
            pcm("input", 16_000) && pcm("output", 24_000)
    }

    private fun recognition(event: JsonObject, type: String?): LiveEvent? {
        fun id() = event.id("item_id")
        return when (type) {
            "input_audio_buffer.speech_started" -> LiveEvent.Onset(id())
            "input_audio_buffer.committed" -> LiveEvent.Boundary(id())
            "conversation.item.input_audio_transcription.text" ->
                LiveEvent.Preview(id(), event.value("text").orEmpty() + event.value("stash").orEmpty())
            "conversation.item.input_audio_transcription.completed" ->
                LiveEvent.Transcribed(id(), event.value("transcript").orEmpty())
            "conversation.item.input_audio_transcription.failed", "session.finished" ->
                LiveEvent.Fault(LiveEvent.Fault.Reason.RECOGNITION)
            else -> null
        }
    }

    private fun output(event: JsonObject, type: String?): LiveEvent? = when (type) {
        "input_audio_buffer.committed" -> LiveEvent.InputAccepted(event.id("item_id"))
        "response.created" -> LiveEvent.Created(event.getValue("response").jsonObject.id("id"))
        "response.audio.delta" -> {
            val bytes = requireNotNull(event.value("delta")?.decodeBase64())
            require(bytes.size > 0 && bytes.size % 2 == 0)
            LiveEvent.Pcm(event.id("response_id"), bytes)
        }
        "response.audio_transcript.delta" ->
            LiveEvent.Caption(event.id("response_id"), event.value("delta").orEmpty())
        "response.audio_transcript.done" ->
            LiveEvent.Caption(event.id("response_id"), event.value("transcript").orEmpty(), final = true)
        "response.done" -> event.getValue("response").jsonObject.let {
            val status = it.value("status")
            require(status in setOf("completed", "failed", "cancelled", "canceled", "incomplete"))
            LiveEvent.Done(it.id("id"), status == "completed")
        }
        else -> null // No server-supplied tool arguments or actions are trusted.
    }

    private fun JsonObject.value(field: String) = (get(field) as? JsonPrimitive)?.contentOrNull
    private fun JsonObject.matches(field: String, expected: String) = field !in this || value(field) == expected
    private fun JsonObject.id(field: String) = requireNotNull(value(field)?.takeIf {
        it.length in 1..256 && it.none { c -> c.isWhitespace() || c.isISOControl() }
    })

    companion object {
        const val MAX_IMAGE_CHARS = 256 * 1024
    }
}
