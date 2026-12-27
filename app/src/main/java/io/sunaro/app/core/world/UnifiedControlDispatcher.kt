// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.world

import io.sunaro.app.R
import io.sunaro.app.core.actuator.ActionCommand
import io.sunaro.app.core.actuator.ActuatorHub
import io.sunaro.app.core.actuator.ActuatorResult
import io.sunaro.app.core.actuator.ComfortChannel
import io.sunaro.app.core.brain.ChatLine
import io.sunaro.app.core.brain.ChatLineKind
import io.sunaro.app.core.brain.ChatRole
import io.sunaro.app.core.evolution.AdaptiveTuner
import io.sunaro.app.core.evolution.HabitKind
import io.sunaro.app.core.evolution.HabitLogStore
import io.sunaro.app.core.store.CoreJson
import kotlinx.serialization.Serializable

@Serializable
internal data class SunaroActionDraft(
    val kind: String = "",
    val verb: String = "toggle",
    val channel: String = "music",
    val fraction: Float = 0.4f,
    val warmth: Float = 0.35f,
    val dim: Float = 0.22f,
    val nodeId: String = "",
    val adapterId: String = "",
    val hour: Int = 8,
    val minute: Int = 0,
    val seconds: Int = 300,
    val title: String = ""
)

data class ControlDispatchResult(
    val cleanedText: String,
    val noticeLine: ChatLine? = null,
    val confirmation: LightConfirmation? = null,
    val suggestion: ActionSuggestion? = null
)

/**
 * Unified smart-home + L1 system control dispatcher embedded directly in Home Chat.
 */
class UnifiedControlDispatcher(
    private val worldHub: WorldHub,
    private val actuators: ActuatorHub,
    private val comfort: ComfortChannel,
    private val tuner: AdaptiveTuner,
    private val habitLog: HabitLogStore,
    private val label: ((Int) -> String)? = null
) {

    fun hasLocalPlan(text: String): Boolean =
        planLights(text, worldHub.nodes.value) != null || inferSafeLocalAction(text) != null ||
            localDevicePlan(text, worldHub.nodes.value) != null

    suspend fun tryLocal(text: String, currentHome: () -> Boolean = { true }): ControlDispatchResult? {
        tryLocalLight(text, currentHome)?.let { return it }
        val command = inferSafeLocalAction(text)
        if (command != null) {
            if (!currentHome()) return null
            return ControlDispatchResult(executeAction(command, emptyList()) ?: "操作未完成")
        }
        val candidate = localDevicePlan(text, worldHub.nodes.value) ?: return null
        if (!currentHome() || worldHub.discovery.value.loading) {
            return ControlDispatchResult(label?.invoke(R.string.device_plan_changed).orEmpty())
        }
        return ControlDispatchResult(label?.invoke(R.string.device_plan_check).orEmpty(), suggestion = candidate)
    }

    suspend fun tryLocalLight(userText: String, currentHome: () -> Boolean = { true }): ControlDispatchResult? {
        val nodes = worldHub.nodes.value
        val plan = planLights(userText, nodes) ?: return null
        if (!currentHome()) return ControlDispatchResult("设备已变化，请刷新后重试。")
        val discovery = worldHub.discovery.value
        if (discovery.loading) return ControlDispatchResult("正在刷新设备，请稍后再试。")
        val saved = worldHub.defaultLamp?.takeIf { plan.simple }
        if (saved != null) {
            // A prior list cannot prove that this is still the user's unique selection.
            val fresh = worldHub.refreshNodes()
            val target = worldHub.currentDefault(saved, fresh)
            if (target == null || !currentHome()) return ControlDispatchResult(
                worldHub.discovery.value.homeAssistantMessage() ?: label?.invoke(R.string.lamp_default_lost)
                    ?: "设备已变化，请刷新后重试。"
            )
            val command = SunaroActionDraft(kind = "node", nodeId = target.id,
                adapterId = target.adapterId, verb = plan.operation.verb)
            return ControlDispatchResult(executeAction(command, fresh) ?: "设备已变化，请刷新后重试。")
        }
        if (plan.options.isEmpty()) {
            if (plan.simple && !worldHub.homeEnabled && nodes.none { it.kind == NodeKind.LIGHT } &&
                WorldProtocol.HOME_ASSISTANT !in discovery.failures) {
                return ControlDispatchResult(label?.invoke(R.string.house_no_lights) ?: "灯光暂不可用。",
                    confirmation = LightConfirmation(emptyList(), plan.operation, demo = true))
            }
            val reason = when {
                discovery.failures.containsKey(WorldProtocol.HOME_ASSISTANT) -> discovery.homeAssistantMessage()
                nodes.none { it.kind == NodeKind.LIGHT } -> label?.invoke(R.string.house_no_lights)
                nodes.any { it.canControlLight() } -> label?.invoke(R.string.house_not_found)
                else -> null
            }
            return ControlDispatchResult(reason ?: "灯光暂不可用，请检查连接并刷新设备。")
        }
        if (!plan.direct) return ControlDispatchResult(
            "请在对话中选择要${if (plan.operation == LampOperation.ON) "打开" else "关闭"}的灯。尚未执行。",
            confirmation = LightConfirmation(plan.options, plan.operation, allowDefault = plan.simple && worldHub.homeEnabled)
        )
        val node = plan.options.single()
        val draft = SunaroActionDraft(kind = "node", nodeId = node.id, adapterId = node.adapterId,
            verb = plan.operation.verb)
        val result = executeAction(draft, nodes) ?: "设备已变化，请刷新后重试。"
        return ControlDispatchResult(result)
    }

    suspend fun processReply(userText: String, rawReply: String): ControlDispatchResult {
        if (rawReply.isNotBlank() && planLights(userText, worldHub.nodes.value)?.simple == true)
            return processModelReply(userText, rawReply)
        return tryLocal(userText) ?: processModelReply(userText, rawReply)
    }

    internal suspend fun processModelReply(userText: String, rawReply: String): ControlDispatchResult {
        val (actionBodies, cleaned) = splitActions(rawReply)
        val parsedList = actionBodies.mapNotNull { jsonStr ->
            runCatching { CoreJson.decodeFromString(SunaroActionDraft.serializer(), jsonStr) }.getOrNull()
        }

        val nodes = worldHub.nodes.value
        // A model tag alone cannot authorize a light. Reject conflicting and ambiguous targets.
        val nodeActions = parsedList.filter { it.kind.equals("node", true) }
        if (nodeActions.isNotEmpty()) {
            if (nodeActions.size > MAX_ACTIONS_PER_TURN) return ControlDispatchResult("设备操作过多，请分开发送。")
            val targets = nodeActions.flatMap { draft ->
                nodes.filter { (draft.adapterId.isBlank() || it.adapterId == draft.adapterId) &&
                    (it.id == draft.nodeId || it.name.equals(draft.nodeId, true)) }
            }
            if (isQuestionOrRefusal(userText)) return ControlDispatchResult("没有操作设备。")
            if (targets.isEmpty()) return ControlDispatchResult("未找到对应设备，请刷新设备列表。")
            if (targets.any { it.kind == NodeKind.LIGHT }) {
                val options = targets.filter { it.canControlLight() }.distinct()
                val op = nodeActions.map { it.verb.lowercase() }.distinct().singleOrNull()
                val operation = when (op) {
                    "on", "turn_on" -> LampOperation.ON
                    "off", "turn_off" -> LampOperation.OFF
                    else -> null
                }
                if (options.isEmpty() || operation == null || targets.any { it.kind != NodeKind.LIGHT }) {
                    return ControlDispatchResult("没有操作设备，请指定要打开或关闭的灯。")
                }
                return ControlDispatchResult("请确认灯光操作，尚未执行。",
                    confirmation = LightConfirmation(options, operation))
            }
        }
        if (actionBodies.size == 1 && !isControlQuestionOrRefusal(userText)) {
            val action = parsedList.singleOrNull()
            if (action != null) {
                val suggestion = describeAction(action, nodes)
                if (suggestion != null && (action.kind != "node" || nodes.any {
                    it.id == action.nodeId && it.adapterId == action.adapterId && it.eligibleLocalDevice(nodes)
                })) return ControlDispatchResult(
                    "请确认操作，尚未执行。", suggestion = suggestion
                )
            }
        }
        // A reply is never proof of user intent.
        return if (actionBodies.isNotEmpty()) ControlDispatchResult("尚未操作。请直接告诉我要执行的具体动作。")
        else ControlDispatchResult(cleaned)
    }

    /** Linear-time tag extraction; avoids quadratic backtracking on repeated unclosed tags. */
    private fun splitActions(raw: String): Pair<List<String>, String> {
        val bodies = ArrayList<String>()
        val cleaned = StringBuilder(raw.length)
        var cursor = 0
        while (true) {
            val open = raw.indexOf(ACTION_OPEN, cursor)
            if (open < 0) {
                cleaned.append(raw, cursor, raw.length)
                break
            }
            val close = raw.indexOf(ACTION_CLOSE, open + ACTION_OPEN.length)
            if (close < 0) {
                cleaned.append(raw, cursor, raw.length)
                break
            }
            cleaned.append(raw, cursor, open)
            bodies += raw.substring(open + ACTION_OPEN.length, close)
            cursor = close + ACTION_CLOSE.length
        }
        return bodies to cleaned.toString().trim()
    }

    /** A tap on the specific requested lamp, with the exact connection that was previewed. */
    internal suspend fun confirmLamp(request: LightConfirmation, node: PhysicalNode): String {
        if (!request.window.claim()) return "确认已过期，请重新发起。"
        val nodes = worldHub.nodes.value
        if (worldHub.discovery.value.loading || request.demo || node !in request.options ||
            !node.canControlLight() || nodes.singleOrNull { it.id == node.id && it.adapterId == node.adapterId } != node)
            return "设备已变化，请刷新后重试。"
        val draft = SunaroActionDraft(kind = "node", nodeId = node.id, adapterId = node.adapterId,
            verb = request.operation.verb)
        return executeAction(draft, nodes) ?: "无法控制这盏灯，请检查连接。"
    }

    internal suspend fun confirm(request: ActionSuggestion): String {
        if (request.action.kind == "node" && !request.window.claim()) return "确认已过期，请重新发起。"
        val nodes = worldHub.nodes.value
        if (request.action.kind == "node") {
            val target = nodes.singleOrNull {
                it.id == request.action.nodeId && it.adapterId == request.action.adapterId
            }
            if (target?.eligibleLocalDevice(nodes) != true) return "目标已发生变化，请重新确认。"
        }
        val now = describeAction(request.action, nodes)
        if (now == null || now.label != request.label || now.connection != request.connection ||
            (request.action.kind == "node" && worldHub.discovery.value.loading))
            return "目标已发生变化，请重新确认。"
        return executeAction(request.action, nodes) ?: "未能执行，请重新确认。"
    }

    private suspend fun executeAction(action: SunaroActionDraft, nodes: List<PhysicalNode>): String? {
        return when (action.kind.lowercase()) {
            "comfort" -> {
                if (action.verb.equals("off", true) || action.verb.equals("reset", true)) {
                    comfort.reset()
                    tuner.observeUserManualAction("l1.comfort", "chat_comfort_off")
                    habitLog.record(HabitKind.MANUAL_CONTROL, "l1.comfort", "对话关闭护眼")
                    "已执行：关闭护眼暖光蒙版"
                } else {
                    comfort.setWarmth(action.warmth.coerceIn(0f, 0.6f))
                    comfort.setDim(action.dim.coerceIn(0f, 0.7f))
                    tuner.observeUserManualAction("l1.comfort", "chat_comfort_on")
                    habitLog.record(HabitKind.MANUAL_CONTROL, "l1.comfort", "对话开启护眼")
                    "已执行：夜间护眼暖光已开启"
                }
            }
            "dnd" -> {
                val verb = action.verb.lowercase().ifBlank { "priority" }
                val result = actuators.dispatch(ActionCommand("l1.dnd", verb))
                if (result is ActuatorResult.Done) {
                    tuner.observeUserManualAction("l1.dnd", "chat_dnd_$verb")
                    habitLog.record(HabitKind.MANUAL_CONTROL, "l1.dnd", "对话切换勿扰:$verb")
                }
                formatResult("勿扰模式", result)
            }
            "volume" -> {
                val verb = action.verb.lowercase().ifBlank { "set" }
                val args = buildMap {
                    put("channel", action.channel.ifBlank { "music" })
                    if (verb == "set") put("fraction", action.fraction.coerceIn(0f, 1f).toString())
                }
                val result = actuators.dispatch(ActionCommand("l1.volume", verb, args))
                if (result is ActuatorResult.Done) {
                    tuner.observeUserManualAction("l1.volume", "chat_volume_$verb")
                    habitLog.record(HabitKind.MANUAL_CONTROL, "l1.volume", "对话调节音量:$verb")
                }
                formatResult("音量调节", result)
            }
            "media" -> {
                val verb = action.verb.lowercase().ifBlank { "play_pause" }
                habitLog.record(HabitKind.MANUAL_CONTROL, "l1.media", "对话控制媒体:$verb")
                formatResult("媒体控制", actuators.dispatch(ActionCommand("l1.media", verb)))
            }
            "schedule" -> {
                val verb = action.verb.lowercase().ifBlank { "alarm" }
                val args = mapOf(
                    "hour" to action.hour.toString(),
                    "minute" to action.minute.toString(),
                    "seconds" to action.seconds.toString(),
                    "title" to action.title,
                    "label" to action.title
                )
                habitLog.record(HabitKind.MANUAL_CONTROL, "l1.schedule", "对话设定日程:$verb")
                formatResult("日程与闹钟", actuators.dispatch(ActionCommand("l1.schedule", verb, args)))
            }
            "node" -> {
                if (action.nodeId.isBlank()) return null
                val candidates = nodes.filter { action.adapterId.isBlank() || it.adapterId == action.adapterId }
                val target = candidates.filter { it.id == action.nodeId }
                    .ifEmpty { candidates.filter { it.name.equals(action.nodeId, ignoreCase = true) } }
                    .singleOrNull() ?: return null
                if (target.kind == NodeKind.SENSOR || target.state["state"] == "unavailable") return null
                if (target.kind == NodeKind.SCENE && action.verb !in setOf("on", "turn_on")) return null
                if (target.kind == NodeKind.LIGHT && (!target.canControlLight() || action.verb !in setOf("on", "off"))) return null
                val adapterId = target.adapterId
                val res = actuators.dispatch(
                    ActionCommand("world:$adapterId", action.verb.ifBlank { "toggle" }, target.dispatchParams())
                )
                habitLog.record(HabitKind.WORLD_ACTION, "world:$adapterId", "控制设备")
                if (res is ActuatorResult.Done && target.protocol == WorldProtocol.HOME_ASSISTANT) {
                    val refreshed = worldHub.refreshNodes()
                    if (target.isAvailableLamp()) target.reportedLightResult(action.verb, refreshed)
                    else target.reportedDeviceResult(action.verb, refreshed, res.message)
                } else formatResult(target.name.sanitizeForDisplay(), res)
            }
            else -> null
        }
    }

    // The character 勿 names a setting in 勿扰, but remains a refusal in 请勿开启勿扰.
    private fun isControlQuestionOrRefusal(text: String) =
        isQuestionOrRefusal(text.replace("勿扰", "免打扰"))

    private fun inferSafeLocalAction(userText: String): SunaroActionDraft? {
        if (isControlQuestionOrRefusal(userText)) return null
        val command = userText.trim().trimEnd('。', '！', '!').removePrefix("请").trim().removePrefix("帮我").trim()
        return when (command) {
            "关闭护眼", "恢复亮度", "关闭护眼模式" -> SunaroActionDraft(kind = "comfort", verb = "off")
            "打开护眼", "开启护眼", "开启护眼模式", "开启护眼柔光", "开暖光" ->
                SunaroActionDraft(kind = "comfort", verb = "on", warmth = 0.36f, dim = 0.22f)
            "关闭勿扰", "关闭勿扰模式" -> SunaroActionDraft(kind = "dnd", verb = "off")
            "开启勿扰", "打开勿扰", "开启勿扰模式", "打开勿扰模式" -> SunaroActionDraft(kind = "dnd", verb = "priority")
            "下一首" -> SunaroActionDraft(kind = "media", verb = "next")
            "上一首" -> SunaroActionDraft(kind = "media", verb = "previous")
            "暂停播放", "暂停音乐" -> SunaroActionDraft(kind = "media", verb = "pause")
            "继续播放", "播放音乐" -> SunaroActionDraft(kind = "media", verb = "play")
            "静音", "媒体静音" -> SunaroActionDraft(kind = "volume", verb = "mute", channel = "music")
            else -> null
        }
    }

    private fun formatResult(label: String, result: ActuatorResult): String = when (result) {
        is ActuatorResult.Done -> "$label：${result.message.sanitizeForDisplay()}"
        is ActuatorResult.Failed -> "$label 失败：${result.error.sanitizeForDisplay()}（未确认变更）"
        is ActuatorResult.Unavailable -> "$label 暂不可用：${result.reason.sanitizeForDisplay()}（未执行）"
        is ActuatorResult.NeedsPermission -> "$label 需要授予对应系统权限"
    }

    companion object {
        private const val MAX_ACTIONS_PER_TURN = 4
        private const val ACTION_OPEN = "<world_action>"
        private const val ACTION_CLOSE = "</world_action>"
    }
}
