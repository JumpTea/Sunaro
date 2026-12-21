// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.hub

import io.sunaro.app.core.actuator.ComfortState
import kotlinx.serialization.Serializable
import kotlinx.coroutines.CancellationException

internal data class Speaker(
    val level: Int,
    val max: Int,
    val builtInOnly: Boolean,
    val playing: Boolean,
    val changeable: Boolean
) {
    val canMute get() = builtInOnly && playing && changeable && level in 1..max && max in 1..1024
}

@Serializable
internal data class AudioUndo(val level: Int, val max: Int, val at: Long) {
    fun valid() = at > 0 && level in 1..max && max in 1..1024
    fun fresh(now: Long) = valid() && now >= at &&
        (at > Long.MAX_VALUE - RESTORE_WINDOW || now <= at + RESTORE_WINDOW)
    fun fits(current: Speaker, now: Long) = fresh(now) && current.builtInOnly && current.changeable &&
        current.level == 0 && current.max == max

    companion object { const val RESTORE_WINDOW = 30 * 60_000L }
}

internal interface DevicePort {
    val comfort: ComfortState
    fun swap(before: ComfortState, after: ComfortState): Boolean
    fun bluetoothPresent(): Boolean
    fun speaker(): Speaker?
    fun change(expected: Speaker, level: Int): Boolean
    fun manual(target: String): Boolean
    fun conflict(target: String): Boolean
    suspend fun playback(action: Playback): Boolean = false
}

/** Only reversible warmth and the media stream. Restoring volume requires a separate user intent. */
internal class HubActions(private val port: DevicePort) {
    private var tint: Pair<ComfortState, ComfortState>? = null
    val readingActive get() = tint?.second == port.comfort

    fun startReading(): Outcome {
        if (port.conflict(COMFORT)) return Outcome.CONFLICT
        val before = port.comfort
        if (port.manual(COMFORT) || before != ComfortState()) return Outcome.MANUAL
        val after = before.copy(warmth = 0.24f)
        if (!port.swap(before, after)) return Outcome.MANUAL
        tint = before to after
        return Outcome.READING_ON
    }

    fun endReading(): Outcome? {
        val (before, after) = tint ?: return null
        if (port.manual(COMFORT)) {
            tint = null
            return Outcome.MANUAL
        }
        if (!port.swap(after, before)) {
            if (port.comfort != after) tint = null
            return Outcome.MANUAL
        }
        tint = null
        return Outcome.READING_OFF
    }

    fun mute(at: Long, record: (AudioUndo?) -> Boolean): Outcome {
        if (port.conflict(VOLUME)) return Outcome.CONFLICT
        if (port.manual(VOLUME)) return Outcome.MANUAL
        val before = port.speaker() ?: return Outcome.FAILED
        if (!before.canMute) return Outcome.SKIPPED
        val undo = AudioUndo(before.level, before.max, at)
        if (!undo.valid()) return Outcome.SAVE_FAILED
        if (!record(undo)) return Outcome.SAVE_FAILED
        if (port.manual(VOLUME) || port.conflict(VOLUME) || !port.change(before, 0)) {
            return if (record(null)) Outcome.AUDIO_CHANGED else Outcome.SAVE_FAILED
        }
        val current = port.speaker()
        return if (current != null && current.level == 0 && current.max == before.max &&
            current.builtInOnly) Outcome.MUTED else Outcome.UNKNOWN
    }

    fun restore(undo: AudioUndo, now: Long): Outcome {
        val current = port.speaker() ?: return Outcome.FAILED
        if (!undo.fits(current, now) || port.manual(VOLUME) || port.conflict(VOLUME) ||
            !port.change(current, undo.level)) {
            return Outcome.AUDIO_CHANGED
        }
        val after = port.speaker()
        return if (after != null && after.builtInOnly && after.level == undo.level && after.max == undo.max) {
            Outcome.RESTORED
        } else Outcome.UNKNOWN
    }

    private companion object {
        const val COMFORT = "l1.comfort"
        const val VOLUME = "l1.volume"
    }
}

internal fun MobileHub.apply(request: Demand?) {
    try {
        log(when (request) {
            Demand.START_READING -> if (config.allows(Scene.READING)) actions.startReading() else null
            Demand.STOP_READING -> actions.endReading()
            Demand.PROTECT_AUDIO -> if (config.allows(Scene.AUDIO)) {
                actions.mute(now()) { save(config.copy(muted = it)) }
            } else null
            null -> null
        })
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        log(Outcome.UNKNOWN)
    }
}

internal suspend fun MobileHub.restore(expected: AudioUndo) = locked {
    if (config.muted != expected) return@locked false
    if (!save(config.copy(muted = null))) return@locked false
    val result = try { actions.restore(expected, now()) }
    catch (e: CancellationException) { throw e }
    catch (_: Exception) { Outcome.UNKNOWN }
    log(result)
    result == Outcome.RESTORED
}

internal suspend fun MobileHub.stopReading() = locked { log(actions.endReading()) }
