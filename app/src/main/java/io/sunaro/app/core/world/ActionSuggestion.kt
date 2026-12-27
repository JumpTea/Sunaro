// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.world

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
            "off", "reset" -> "关闭护眼"
            "on" -> if (a.warmth in 0f..0.6f && a.dim in 0f..0.7f)
                "暖光 ${(a.warmth * 100).toInt()}% · 降亮 ${(a.dim * 100).toInt()}%" else null
            else -> null
        }
        "dnd" -> mapOf("priority" to "仅优先通知", "alarms" to "仅闹钟", "none" to "完全勿扰",
            "off" to "关闭勿扰", "restore" to "恢复之前的勿扰模式")[a.verb]
        "media" -> mapOf("pause" to "暂停播放", "play" to "继续播放", "next" to "下一首",
            "previous" to "上一首", "play_pause" to "切换播放状态")[a.verb]
        "volume" -> {
            val channel = mapOf("music" to "媒体", "ring" to "铃声", "notification" to "通知",
                "alarm" to "闹钟")[a.channel] ?: return null
            when (a.verb) {
                "mute" -> "$channel 静音"
                "restore" -> "恢复 $channel 音量"
                "set" -> if (a.fraction in 0f..1f) "$channel 音量 ${(a.fraction * 100).toInt()}%" else null
                else -> null
            }
        }
        "schedule" -> {
            if (!safeLabelText(a.title, 80)) return null
            when (a.verb) {
                "alarm" -> if (a.hour in 0..23 && a.minute in 0..59)
                    "设置闹钟 %02d:%02d".format(a.hour, a.minute) + " " + a.title else null
                "timer" -> if (a.seconds in 5..86400) "倒计时 ${a.seconds} 秒 ${a.title}" else null
                "calendar" -> "打开系统日历创建日程 ${a.title}"
                else -> null
            }
        }
        "node" -> {
            val n = nodes.singleOrNull { it.id == a.nodeId && it.adapterId == a.adapterId } ?: return null
            connection = n.connection
            if (n.state["state"] in setOf("unavailable","unknown")) return null
            val op = when (a.verb) { "on" -> "开启"; "off" -> "关闭"; else -> return null }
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
