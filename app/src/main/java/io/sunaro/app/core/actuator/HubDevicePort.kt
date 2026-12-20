// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.actuator

import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import io.sunaro.app.core.evolution.AdaptiveTuner
import io.sunaro.app.core.evolution.RuleBook
import io.sunaro.app.core.hub.DevicePort
import io.sunaro.app.core.hub.Speaker
import io.sunaro.app.core.hub.Playback

/** Narrow, typed actuator access. Rule patches and model output cannot call these methods. */
internal class HubDevicePort(
    private val hub: ActuatorHub,
    private val rules: RuleBook,
    private val tuner: AdaptiveTuner
) : DevicePort {
    private val channel get() = (hub.get("l1.comfort") as? ComfortActuator)?.guardedChannel
    private val audio get() = (hub.get("l1.volume") as? VolumeActuator)?.mediaService

    override val comfort get() = channel?.state?.value ?: ComfortState()

    override fun swap(before: ComfortState, after: ComfortState) =
        channel?.replaceIfUnchanged(before, after) == true

    override fun manual(target: String) = tuner.manuallyControlled(target)

    override suspend fun playback(action: Playback): Boolean {
        val service = audio ?: return false
        val active = runCatching { service.isMusicActive }.getOrNull() ?: return false
        if (active != (action == Playback.PAUSE)) return false
        val verb = if (action == Playback.PAUSE) "pause" else "play"
        return hub.dispatch(ActionCommand("l1.media", verb)) is ActuatorResult.Done
    }

    override fun conflict(target: String) = rules.activeRules().any { rule ->
        rule.actions.any { it.target == target }
    }

    override fun bluetoothPresent(): Boolean = runCatching {
        audio?.getDevices(AudioManager.GET_DEVICES_OUTPUTS)?.any {
            it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                Build.VERSION.SDK_INT >= 31 && (it.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                    it.type == AudioDeviceInfo.TYPE_BLE_SPEAKER)
        } == true
    }.getOrDefault(false)

    override fun speaker(): Speaker? = runCatching {
        val service = audio ?: return null
        val outputs = service.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        val speaker = outputs.any { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
        val builtIn = speaker && outputs.all {
            when (it.type) {
                AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_BUILTIN_EARPIECE,
                AudioDeviceInfo.TYPE_TELEPHONY -> true
                else -> Build.VERSION.SDK_INT >= 31 && it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE
            }
        }
        Speaker(
            service.getStreamVolume(AudioManager.STREAM_MUSIC),
            service.getStreamMaxVolume(AudioManager.STREAM_MUSIC),
            builtIn, service.isMusicActive, !service.isVolumeFixed && service.mode == AudioManager.MODE_NORMAL
        )
    }.getOrNull()

    override fun change(expected: Speaker, level: Int): Boolean {
        if (level !in 0..expected.max || !expected.builtInOnly || !expected.changeable ||
            expected != speaker() || manual("l1.volume")) return false
        val service = audio ?: return false
        service.setStreamVolume(AudioManager.STREAM_MUSIC, level, 0)
        return true
    }
}
