// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.voice

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import io.sunaro.app.R
import io.sunaro.app.core.voice.VoiceAudioRecovery.Action
import io.sunaro.app.core.voice.VoiceAudioRecovery.Event
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job

internal fun AudioManager.headsets(): Set<Int> = getDevices(AudioManager.GET_DEVICES_OUTPUTS)
    .filter {
        when (it.type) {
            AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE,
            AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER -> true
            else -> false
        }
    }.mapTo(mutableSetOf()) { it.id }

/** A connected Bluetooth speaker does not isolate the microphone. Prefer the
 * actual communication route, falling back to known headphones on older APIs. */
internal fun AudioManager.usesHeadphones(): Boolean = runCatching {
    fun isolated(type: Int) = when (type) {
        AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
        AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_BLE_HEADSET,
        AudioDeviceInfo.TYPE_HEARING_AID -> true
        else -> false
    }
    if (Build.VERSION.SDK_INT >= 31) communicationDevice?.let { return@runCatching isolated(it.type) }
    getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { isolated(it.type) }
}.getOrDefault(false)

/** Focus and device callbacks are scoped to one foreground owner, including the wait for gain. */
internal class VoiceAudioSession(
    private val context: Context,
    private val audio: AudioManager,
    private val state: MutableStateFlow<VoiceLiveState>,
    private val stopAudio: () -> Unit
) {
    private val events = Channel<Event>(Channel.UNLIMITED)
    fun routeChanged() { events.trySend(Event.ROUTE_CHANGED) }

    suspend fun run(listen: suspend () -> Unit) {
        val owner = currentCoroutineContext().job
        val handler = Handler(Looper.getMainLooper())
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(voiceAudioAttributes(true))
            .setWillPauseWhenDucked(true)
            .setAcceptsDelayedFocusGain(true)
            .setOnAudioFocusChangeListener({ focus ->
                when (focus) {
                    AudioManager.AUDIOFOCUS_GAIN -> events.trySend(Event.GAIN)
                    AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> events.trySend(Event.TRANSIENT)
                    AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> events.trySend(Event.DUCK)
                    AudioManager.AUDIOFOCUS_LOSS -> events.trySend(Event.LOSS)
                }
            }, handler).build()
        val devices = object : AudioDeviceCallback() {
            private var previous = runCatching { audio.headsets() }.getOrNull()
            private fun refresh() {
                // Registration itself delivers all connected devices.
                val next = runCatching { audio.headsets() }.getOrNull() ?: return
                if (previous != next) routeChanged()
                previous = next
            }
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) = refresh()
            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) = refresh()
        }
        try {
            val initial = runCatching { audio.requestAudioFocus(request) }.getOrNull()
            events.trySend(when (initial) {
                AudioManager.AUDIOFOCUS_REQUEST_GRANTED -> Event.GAIN
                AudioManager.AUDIOFOCUS_REQUEST_DELAYED -> Event.TRANSIENT
                else -> Event.LOSS
            })
            runCatching { audio.registerAudioDeviceCallback(devices, handler) }
            var waiting = false
            VoiceAudioRecovery().run(events, change = { action ->
                val hint = when (action) {
                    Action.PAUSE -> context.getString(R.string.voice_focus_lost)
                    Action.WAIT -> context.getString(R.string.voice_focus_wait)
                    else -> ""
                }
                if (action != Action.LISTEN) stopAudio()
                state.update { old ->
                    when {
                        !owner.isActive || old.paused && !waiting -> old
                        hint.isNotEmpty() -> old.copy(paused = true).interrupted(hint)
                        waiting || action == Action.REBIND -> old.copy(paused = false).interrupted()
                        else -> old
                    }
                }
                waiting = action == Action.WAIT
            }) {
                listen()
                currentCoroutineContext().ensureActive()
                // A normal return (for example an account error) releases focus until manual resume.
                events.close()
            }
        } finally {
            events.close()
            runCatching { audio.unregisterAudioDeviceCallback(devices) }
            runCatching { audio.abandonAudioFocusRequest(request) }
        }
    }
}
