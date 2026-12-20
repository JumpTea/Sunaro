// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.hub

import io.sunaro.app.core.bus.Signal
import io.sunaro.app.core.bus.Topics

internal enum class Outcome {
    READING_ON, READING_OFF, MANUAL, CONFLICT, SKIPPED, MUTED, RESTORED,
    AUDIO_CHANGED, FAILED, UNKNOWN, SAVE_FAILED, MEDIA_SENT, MEDIA_UNAVAILABLE, FREE_AGAIN, CHARGING
}

internal data class Trace(val at: Long, val outcome: Outcome)
internal data class LightSample(val id: Long, val value: Int, val elapsed: Long)
internal enum class Demand { START_READING, STOP_READING, PROTECT_AUDIO }

/** Joins only current public sensor facts. No free-form command is accepted. */
internal class HubReflex {
    private var faceDownAt: Long? = null
    private var powerAt: Long? = null
    private var power = Quiet.NONE
    private var previousCharge: Double? = null
    var powerRecovered = false
        private set
    private var connected = false
    private var darkSince: Long? = null
    private var inDark = false
    private var lastDarkStart: Long? = null
    private var lastDisconnect: Long? = null
    private val lastAt = mutableMapOf<String, Long>()
    private var sequence = 0L
    private var labelledAt: Long? = null
    private var sample: LightSample? = null

    fun light(elapsed: Long) = sample?.takeIf {
        elapsed - it.elapsed in 0..POSE_TTL && labelledAt?.let { at -> elapsed - at >= FEEDBACK_GAP } != false
    }

    fun labelled(elapsed: Long) { labelledAt = elapsed; sample = null }

    fun quiet(elapsed: Long): Quiet = when {
        faceDownAt?.let { elapsed - it in 0..POSE_TTL } == true -> Quiet.FACE_DOWN
        powerAt?.let { elapsed - it in 0..POWER_TTL } == true -> power
        else -> Quiet.NONE
    }

    fun nextRefresh(elapsed: Long): Long? = listOfNotNull(
        faceDownAt?.plus(POSE_TTL + 1),
        sample?.elapsed?.plus(POSE_TTL + 1),
        powerAt?.takeIf { power != Quiet.NONE }?.plus(POWER_TTL + 1)
    ).filter { it > elapsed }.minOrNull()?.minus(elapsed)

    fun reset(scene: Scene) {
        when (scene) {
            Scene.READING -> {
                darkSince = null
                inDark = false
                sample = null
                lastAt.remove(Topics.HW_SENSOR)
            }
            Scene.AUDIO -> {
                connected = false
                lastAt.remove(Topics.HW_AUDIO_ROUTE)
            }
            Scene.INBOX -> {
                faceDownAt = null
                powerAt = null
                previousCharge = null
                lastAt.remove(Topics.HW_BATTERY)
            }
            else -> Unit
        }
    }

    fun primeAudio(bluetooth: Boolean) { connected = bluetooth }

    fun accept(config: HubConfig, signal: Signal, now: Long, elapsed: Long): Demand? {
        powerRecovered = false
        if (!config.running) return null
        val topic = signal.topic
        val ttl = if (topic == Topics.HW_BATTERY) POWER_TTL else 5_000L
        if (signal.at <= 0 || now - signal.at !in 0..ttl) return null
        val previous = lastAt[topic]
        if (previous != null && signal.at <= previous && previous <= now) return null
        if (topic !in hardware) return null
        lastAt[topic] = signal.at
        when (topic) {
            Topics.HW_BATTERY -> if (config.allows(Scene.INBOX)) {
                val level = signal.values["level"]?.takeIf { it in 0.0..100.0 }
                val temp = signal.values["tempC"]?.takeIf { it in -40.0..100.0 }
                powerRecovered = previousCharge == 0.0 && signal.values["charging"] == 1.0
                previousCharge = signal.values["charging"]
                powerAt = elapsed - (now - signal.at)
                power = when {
                    temp != null && temp >= 42.0 -> Quiet.HOT
                    signal.values["charging"] == 0.0 && level != null && level <= 20.0 -> Quiet.LOW_BATTERY
                    else -> Quiet.NONE
                }
            }
            Topics.HW_SENSOR -> {
                val down = signal.values["faceDown"] == 1.0
                if (config.allows(Scene.INBOX)) faceDownAt = if (down) elapsed else null
                if (!config.allows(Scene.READING)) return null
                val lux = signal.values["lux"]?.takeIf { it.isFinite() && it >= 0 } ?: return null
                if (down || signal.values["near"] != 0.0) {
                    darkSince = null
                    sample = null
                    return null
                }
                val bucket = lux.toInt().coerceAtMost(Decision.READING.featureMax)
                if (config.eligible(Decision.READING)) sample = LightSample(++sequence, bucket, elapsed)
                val threshold = config.reading.current.threshold
                if (lux >= threshold + 3) {
                    darkSince = null
                    if (!inDark) return null
                    inDark = false
                    return Demand.STOP_READING
                }
                if (inDark) return null
                if (lux >= threshold) {
                    darkSince = null
                    return null
                }
                val since = darkSince
                if (since == null || elapsed - since !in 0..POSE_TTL) {
                    darkSince = elapsed
                    return null
                }
                if (elapsed - since < 1_200L || lastDarkStart?.let { elapsed - it < 60_000L } == true) return null
                lastDarkStart = elapsed
                inDark = true
                return Demand.START_READING
            }
            Topics.HW_AUDIO_ROUTE -> if (config.allows(Scene.AUDIO) && signal.tags["kind"] == "bt_audio") {
                val wasConnected = connected
                connected = when (signal.values["connected"]) {
                    1.0 -> true
                    0.0 -> false
                    else -> return null
                }
                if (!wasConnected || connected || lastDisconnect?.let { elapsed - it < 5_000L } == true) return null
                lastDisconnect = elapsed
                return Demand.PROTECT_AUDIO
            }
        }
        return null
    }

    companion object {
        const val POSE_TTL = 45_000L
        const val POWER_TTL = 30 * 60_000L
        const val FEEDBACK_GAP = 60_000L
        val hardware = setOf(Topics.HW_BATTERY, Topics.HW_SENSOR, Topics.HW_AUDIO_ROUTE)
    }
}
