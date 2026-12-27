// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.hub

import kotlinx.serialization.Serializable
import kotlinx.coroutines.CancellationException

internal enum class Outcome {
    RESTORED, AUDIO_CHANGED, FAILED, UNKNOWN, MEDIA_SENT, MEDIA_UNAVAILABLE, FREE_AGAIN
}

internal data class Trace(val at: Long, val outcome: Outcome)

internal data class Speaker(
    val level: Int,
    val max: Int,
    val builtInOnly: Boolean,
    val playing: Boolean,
    val changeable: Boolean
)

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
    fun speaker(): Speaker?
    fun change(expected: Speaker, level: Int): Boolean
    fun manual(target: String): Boolean
    fun conflict(target: String): Boolean
    suspend fun playback(action: Playback): Boolean = false
}

/** A user can still undo a recent mute made before upgrading. */
internal class HubActions(private val port: DevicePort) {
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
        const val VOLUME = "l1.volume"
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
