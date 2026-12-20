// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.world

import kotlinx.serialization.Serializable

@Serializable
enum class WorldProtocol {
    HOME_ASSISTANT,
    MQTT,
    WEBHOOK,
    BLE,
    NFC
}

@Serializable
enum class NodeKind {
    LIGHT,
    CLIMATE,
    SWITCH,
    SENSOR,
    SCENE,
    TAG
}

@Serializable
data class PhysicalNode(
    val id: String,
    val adapterId: String,
    val protocol: WorldProtocol,
    val kind: NodeKind,
    val name: String,
    val state: Map<String, String> = emptyMap(),
    @kotlinx.serialization.Transient internal val connection: Long = 0L
)

internal const val HOME_CONNECTION = "_homeConnection"

internal fun PhysicalNode.dispatchParams(): Map<String, String> = when (protocol) {
    WorldProtocol.HOME_ASSISTANT, WorldProtocol.MQTT, WorldProtocol.WEBHOOK ->
        mapOf("nodeId" to id, HOME_CONNECTION to connection.toString())
    else -> mapOf("nodeId" to id)
}

@Serializable
data class WorldAction(
    val nodeId: String,
    val verb: String,
    val params: Map<String, String> = emptyMap()
) {
    internal fun matchesConnection(current: Long) = params[HOME_CONNECTION]?.toLongOrNull() == current
    internal fun publicParams() = params - HOME_CONNECTION
}

@Serializable
enum class LampOperation(val label: String, val verb: String) {
    ON("打开灯光", "on"), OFF("关闭灯光", "off")
}

fun PhysicalNode.isAvailableLamp() = protocol == WorldProtocol.HOME_ASSISTANT && canControlLight()

fun PhysicalNode.canControlLight() = kind == NodeKind.LIGHT &&
    state["state"] !in setOf("unavailable", "unknown")

fun PhysicalNode.reportedLightResult(verb: String, discovered: List<PhysicalNode>): String {
    val current = discovered.singleOrNull { it.adapterId == adapterId && it.id == id && it.connection == connection }
    val expected = when (verb) {
        "on", "off" -> verb
        "toggle" -> when (state["state"]) {
            "on" -> "off"
            "off" -> "on"
            else -> null
        }
        else -> null
    }
    return if (expected != null && current?.state?.get("state") == expected) {
        "$name · 设备报告${if (expected == "on") "已开启" else "已关闭"}"
    } else {
        "$name · 请求已接收，尚未确认灯光状态。"
    }
}

fun PhysicalNode.quickVerb(): String? = when {
    kind == NodeKind.SENSOR -> null
    state["state"] == "unavailable" || (kind == NodeKind.LIGHT && !canControlLight()) -> null
    protocol != WorldProtocol.HOME_ASSISTANT -> "toggle"
    kind == NodeKind.SCENE -> "on"
    kind == NodeKind.CLIMATE -> null
    else -> "toggle"
}

internal fun localDeviceCommand(text: String, nodes: List<PhysicalNode>): Pair<PhysicalNode, String>? {
    if (isQuestionOrRefusal(text)) return null
    val command = text.trim().trimEnd('。', '！', '!').removePrefix("请").trim().removePrefix("帮我").trim()
    val verbs = mapOf("打开" to "on", "开启" to "on", "启动" to "on", "关闭" to "off", "关掉" to "off")
    val reverse = command.startsWith("把")
    val word = verbs.keys.firstOrNull {
        if (reverse) command.endsWith(it) else command.startsWith(it)
    } ?: return null
    val name = if (reverse) command.removePrefix("把").removeSuffix(word).trim()
        else command.removePrefix(word).trim()
    if (name.isBlank()) return null
    val node = nodes.singleOrNull { it.name.trim().equals(name, ignoreCase = true) } ?: return null
    val verb = verbs.getValue(word)
    if (node.kind == NodeKind.SENSOR || node.state["state"] in setOf("unavailable", "unknown")) return null
    if (node.kind == NodeKind.LIGHT && !node.canControlLight()) return null
    if (node.kind == NodeKind.SCENE && verb != "on") return null
    return node to verb
}
