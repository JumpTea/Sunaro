// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.shell

import io.sunaro.app.uiString
import io.sunaro.app.R
import android.app.NotificationManager
import androidx.lifecycle.viewModelScope
import io.sunaro.app.core.actuator.ActionCommand
import io.sunaro.app.core.actuator.ActuatorResult
import io.sunaro.app.core.actuator.DndActuator
import io.sunaro.app.core.actuator.VolumeActuator
import io.sunaro.app.core.evolution.HabitKind
import kotlinx.coroutines.launch

fun SunaroViewModel.getVolumeFraction(channel: String): Float {
    val act = core.actuators.get("l1.volume") as? VolumeActuator
    return act?.getFraction(channel) ?: 0.5f
}

fun SunaroViewModel.setVolumeFraction(channel: String, fraction: Float) {
    val act = core.actuators.get("l1.volume") as? VolumeActuator ?: return
    act.setFraction(channel, fraction)
    core.tuner.observeUserManualAction("l1.volume", "ui_volume_$channel")
}

fun SunaroViewModel.hasDndAccess(): Boolean =
    core.actuators.get("l1.dnd")?.available() == true

fun SunaroViewModel.currentDndFilter(): Int {
    val act = core.actuators.get("l1.dnd") as? DndActuator
    return act?.currentFilter() ?: NotificationManager.INTERRUPTION_FILTER_ALL
}

fun SunaroViewModel.setDndMode(verb: String, onDone: (String) -> Unit = {}) {
    viewModelScope.launch {
        // Keep the local habit log vocabulary stable across display languages.
        val verbLabel = when (verb.lowercase()) {
            "off", "restore" -> "关闭"
            "priority", "on" -> "优先"
            "alarms" -> "仅闹钟"
            "none", "silent" -> "完全静音"
            else -> verb
        }
        val res = core.actuators.dispatch(ActionCommand("l1.dnd", verb))
        if (res is ActuatorResult.Done) {
            core.tuner.observeUserManualAction("l1.dnd", "ui_dnd_${verb.lowercase()}")
            core.habitLog.record(HabitKind.MANUAL_CONTROL, "l1.dnd", "手动切换勿扰：$verbLabel")
        }
        val msg = when (res) {
            is ActuatorResult.Done -> res.message
            is ActuatorResult.Failed -> res.error
            is ActuatorResult.Unavailable -> res.reason
            is ActuatorResult.NeedsPermission -> uiString(R.string.ui_sunaro_view_model_phase_b_allow_do_not_disturb_access)
        }
        onDone(msg)
    }
}

fun SunaroViewModel.sendMediaVerb(verb: String) {
    viewModelScope.launch {
        core.actuators.dispatch(ActionCommand("l1.media", verb))
        core.actuators.dispatch(ActionCommand("l1.haptics", "tick"))
    }
}

fun SunaroViewModel.setHapticsEnabled(enabled: Boolean) {
    core.settings.update { it.copy(hapticsEnabled = enabled) }
    if (enabled) {
        viewModelScope.launch {
            core.actuators.dispatch(ActionCommand("l1.haptics", "click"))
        }
    }
}
