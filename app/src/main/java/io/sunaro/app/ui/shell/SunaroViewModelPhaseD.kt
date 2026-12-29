// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.shell

import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.launch
import io.sunaro.app.core.brain.ReasoningEffort
import io.sunaro.app.core.voice.VoiceChannel
import io.sunaro.app.core.voice.VoiceConfig
import io.sunaro.app.core.voice.VoiceLiveState
import kotlinx.coroutines.flow.StateFlow

val SunaroViewModel.voiceLiveState: StateFlow<VoiceLiveState>
    get() = core.voiceLive.state

fun SunaroViewModel.startVoiceLive() = core.voiceLive.startSession()

fun SunaroViewModel.stopVoiceLive() = core.voiceLive.stopSession()

fun SunaroViewModel.toggleVoiceMute() = core.voiceLive.toggleMute()

fun SunaroViewModel.toggleVoicePause() = core.voiceLive.togglePause()

fun SunaroViewModel.toggleVoiceFullDuplex() = core.voiceLive.toggleFullDuplex()

fun SunaroViewModel.setVoiceFullDuplex(enabled: Boolean) = core.voiceLive.setFullDuplex(enabled)

fun SunaroViewModel.tapVoiceOrb() = core.voiceLive.interruptOrFinishListening()

fun SunaroViewModel.setReasoningEffort(effort: ReasoningEffort) {
    if (settings.value.persona == io.sunaro.app.core.brain.HomePersona.NATIVE) {
        val book = core.nativeProfiles.book.value ?: return
        viewModelScope.launch {
            if (!core.nativeProfiles.update(book) { before ->
                before.copy(items = before.items.map {
                    if (it.id == before.active) it.copy(config = it.config.copy(reasoningEffort = effort)) else it
                })
            }) showBanner(io.sunaro.app.uiString(io.sunaro.app.R.string.np_failed))
        }
        return
    }
    setPrimaryReasoningEffort(effort)
}

internal fun SunaroViewModel.setPrimaryReasoningEffort(effort: ReasoningEffort) {
    if (!core.settings.update { it.copy(brain = it.brain.copy(reasoningEffort = effort)) })
        showBanner(io.sunaro.app.uiString(io.sunaro.app.R.string.seek_storage_error))
}

fun SunaroViewModel.cycleReasoningEffort() {
    val entries = ReasoningEffort.entries
    val current = if (settings.value.persona == io.sunaro.app.core.brain.HomePersona.NATIVE)
        core.nativeProfiles.book.value?.selected?.config?.reasoningEffort ?: return
    else settings.value.brain.reasoningEffort
    val nextIdx = (entries.indexOf(current) + 1) % entries.size
    setReasoningEffort(entries[nextIdx])
}

fun SunaroViewModel.updateVoiceConfig(transform: (VoiceConfig) -> VoiceConfig) {
    core.settings.update { cur ->
        cur.copy(voice = transform(cur.voice))
    }
}

internal fun SunaroViewModel.hasVoiceKey(channel: VoiceChannel, config: VoiceConfig): Boolean =
    channel.dedicated(config, core.secrets.get(channel.slot)) != null

internal suspend fun SunaroViewModel.saveVoiceSettings(
    before: VoiceConfig,
    next: VoiceConfig,
    asrInput: String,
    ttsInput: String
): Boolean = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
    if (core.settings.current().voice != before) return@withContext false
    val inputs = mapOf(VoiceChannel.LISTEN to asrInput, VoiceChannel.SPEAK to ttsInput)
    if (inputs.any { (channel, input) -> !channel.valid(next, input) }) return@withContext false
    val old = inputs.keys.associateWith { channel -> core.secrets.get(channel.slot) }
    val written = mutableListOf<VoiceChannel>()
    val saved = inputs.all { (channel, input) ->
        val value = channel.replacement(before, next, input, old[channel]) ?: return@all true
        written += channel
        core.secrets.saveAccount(channel.slot, value)
    }
    val bound = next.copy(boundVoiceKeys = true)
    var applied = false
    if (saved && core.settings.update { state ->
            applied = state.voice == before
            if (applied) state.copy(voice = bound) else state
        } && applied) return@withContext true
    for (channel in written) {
        val previous = old[channel]
        if (previous == null) core.secrets.removeAccount(channel.slot)
        else core.secrets.saveAccount(channel.slot, previous)
    }
    false
}
