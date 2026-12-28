// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.world

import io.sunaro.app.R
import io.sunaro.app.uiString

/** Ephemeral identity, consumed once by the conversation that requested it. */
class ActionSuggestion internal constructor(
    val label: String,
    internal val action: SunaroActionDraft,
    internal val connection: Long? = null
) {
    internal val window = ConfirmationWindow()
}

internal fun describeAction(a: SunaroActionDraft, nodes: List<PhysicalNode>): ActionSuggestion? {
    var connection: Long? = null
    val label = when (a.kind) {
        "comfort" -> when (a.verb) {
            "off", "reset" -> uiString(R.string.ui_device_turn_off_eye_comfort)
            "on" -> if (a.warmth in 0f..0.6f && a.dim in 0f..0.7f)
                uiString(R.string.ui_device_warmth_dimming, (a.warmth * 100).toInt(), (a.dim * 100).toInt()) else null
            else -> null
        }
        "dnd" -> mapOf("priority" to uiString(R.string.ui_device_priority_notifications_only), "alarms" to uiString(R.string.ui_device_alarms_only), "none" to uiString(R.string.ui_device_total_silence),
            "off" to uiString(R.string.ui_device_turn_off_do_not_disturb), "restore" to uiString(R.string.ui_device_restore_do_not_disturb))[a.verb]
        "media" -> mapOf("pause" to uiString(R.string.ui_device_pause_playback), "play" to uiString(R.string.ui_device_resume_playback), "next" to uiString(R.string.ui_device_next_track),
            "previous" to uiString(R.string.ui_device_previous_track), "play_pause" to uiString(R.string.ui_device_toggle_playback))[a.verb]
        "volume" -> {
            val channel = mapOf("music" to uiString(R.string.ui_device_media), "ring" to uiString(R.string.ui_device_ring), "notification" to uiString(R.string.ui_device_notification),
                "alarm" to uiString(R.string.ui_device_alarm))[a.channel] ?: return null
            when (a.verb) {
                "mute" -> uiString(R.string.ui_device_mute, channel)
                "restore" -> uiString(R.string.ui_device_restore_volume, channel)
                "set" -> if (a.fraction in 0f..1f) uiString(R.string.ui_device_volume, channel, (a.fraction * 100).toInt()) else null
                else -> null
            }
        }
        "schedule" -> {
            if (!safeLabelText(a.title, 80)) return null
            when (a.verb) {
                "alarm" -> if (a.hour in 0..23 && a.minute in 0..59)
                    uiString(R.string.ui_device_set_alarm, a.hour, a.minute) + " " + a.title else null
                "timer" -> if (a.seconds in 5..86400) uiString(R.string.ui_device_timer_seconds, a.seconds, a.title) else null
                "calendar" -> uiString(R.string.ui_device_open_calendar, a.title)
                else -> null
            }
        }
        "node" -> {
            val n = nodes.singleOrNull { it.id == a.nodeId && it.adapterId == a.adapterId } ?: return null
            connection = n.connection
            if (n.state["state"] in setOf("unavailable","unknown")) return null
            val op = when (a.verb) { "on" -> uiString(R.string.ui_device_turn_on); "off" -> uiString(R.string.ui_device_turn_off); else -> return null }
            if (n.kind != NodeKind.SWITCH && !(n.kind == NodeKind.SCENE && a.verb == "on")) return null
            if (!isSafeText(n.name) || !isSafeText(n.id) || !isSafeText(n.adapterId)) return null
            "$op ${n.name} · ${n.id} (${n.adapterId})"
        }
        else -> null
    }
    return label?.let { ActionSuggestion(it, a, connection) }
}

private fun safeLabelText(value: String, maxLength: Int): Boolean =
    value.length <= maxLength && isSafeText(value)

private fun isSafeText(value: String): Boolean {
    var offset = 0
    while (offset < value.length) {
        val code = value.codePointAt(offset)
        val type = Character.getType(code)
        if (Character.isISOControl(code) || type == Character.FORMAT.toInt() ||
            type == Character.SURROGATE.toInt() || type == Character.LINE_SEPARATOR.toInt() ||
            type == Character.PARAGRAPH_SEPARATOR.toInt()) {
            return false
        }
        offset += Character.charCount(code)
    }
    return true
}
