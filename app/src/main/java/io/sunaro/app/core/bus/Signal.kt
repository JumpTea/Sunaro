// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.bus

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonPrimitive

/**
 * JSON-safe Double serializer: finite values remain JSON numbers, while NaN and
 * ±Infinity are encoded as explicit sentinel strings so telemetry snapshots never
 * fail to persist or round-trip.
 */
internal object SafeDoubleSerializer : KSerializer<Double> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("io.sunaro.app.core.bus.SafeDouble", PrimitiveKind.DOUBLE)

    override fun serialize(encoder: Encoder, value: Double) {
        if (value.isFinite()) {
            encoder.encodeDouble(value)
            return
        }
        val jsonEncoder = encoder as? JsonEncoder
            ?: throw SerializationException("非有限浮点值需要 JSON 编码器")
        jsonEncoder.encodeJsonElement(JsonPrimitive(encodeNonFinite(value)))
    }

    override fun deserialize(decoder: Decoder): Double {
        if (decoder is JsonDecoder) {
            val primitive = decoder.decodeJsonElement() as? JsonPrimitive
                ?: throw SerializationException("无效的浮点数值")
            if (primitive.isString) {
                return when (val content = primitive.content) {
                    "NaN" -> Double.NaN
                    "Infinity" -> Double.POSITIVE_INFINITY
                    "-Infinity" -> Double.NEGATIVE_INFINITY
                    else -> content.toDoubleOrNull()
                        ?: throw SerializationException("无效的浮点数值: $content")
                }
            }
            return primitive.content.toDoubleOrNull()
                ?: throw SerializationException("无效的浮点数值: ${primitive.content}")
        }
        return decoder.decodeDouble()
    }

    private fun encodeNonFinite(value: Double): String = when {
        value.isNaN() -> "NaN"
        value == Double.POSITIVE_INFINITY -> "Infinity"
        else -> "-Infinity"
    }
}

internal object SignalValuesSerializer : KSerializer<Map<String, Double>> {
    private val delegate = MapSerializer(String.serializer(), SafeDoubleSerializer)
    override val descriptor: SerialDescriptor = delegate.descriptor
    override fun serialize(encoder: Encoder, value: Map<String, Double>) =
        delegate.serialize(encoder, value)

    override fun deserialize(decoder: Decoder): Map<String, Double> =
        delegate.deserialize(decoder)
}

/**
 * Immutable telemetry or domain event routed through [SignalBus].
 */
@Serializable
data class Signal(
    val topic: String,
    @Serializable(with = SignalValuesSerializer::class)
    val values: Map<String, Double> = emptyMap(),
    val tags: Map<String, String> = emptyMap(),
    val at: Long = System.currentTimeMillis()
)

object Topics {
    const val HW_BATTERY = "hw.battery"
    const val HW_SENSOR = "hw.sensor"
    const val HW_AUDIO_ROUTE = "hw.audio_route"
    const val INFO_NOTIFICATION = "info.notification"
    const val INFO_TRANSCRIPT = "info.transcript"
    const val WORLD_NFC_TAG = "world.nfc"
    const val REFLEX_FIRED = "reflex.fired"
    const val REFLEX_NOTICE = "reflex.notice"
    const val EVO_FEEDBACK = "evo.feedback"
    const val EVO_OVERRIDE = "evo.override"
    const val BRAIN_MOOD = "brain.mood"
    const val AGENT_SUGGEST = "agent.suggest"
    const val ACT_RESULT = "act.result"
    const val MEMORY_DREAM = "memory.dream"
}
